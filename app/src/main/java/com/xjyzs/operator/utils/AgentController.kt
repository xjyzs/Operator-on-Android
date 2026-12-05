package com.xjyzs.operator.utils

import android.app.NotificationManager
import android.content.Context.NOTIFICATION_SERVICE
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xjyzs.operator.DialogActivity
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.R
import com.xjyzs.operator.RemoteBridge
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.ChatRepository
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.InlineImageItem
import com.xjyzs.operator.utils.data.ModelConfigRepository
import com.xjyzs.operator.utils.data.Role
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.data.Status
import com.xjyzs.operator.utils.data.ToolCall
import com.xjyzs.operator.utils.data.toApiMessages
import com.xjyzs.operator.utils.execute.ActionFeedback
import com.xjyzs.operator.utils.execute.AgentTools
import com.xjyzs.operator.utils.execute.CPUFreq
import com.xjyzs.operator.utils.execute.CapturedLayout
import com.xjyzs.operator.utils.execute.DeviceUiActionDriver
import com.xjyzs.operator.utils.execute.MESSAGE_USING_LAUNCH
import com.xjyzs.operator.utils.execute.ShellExecutor
import com.xjyzs.operator.utils.execute.UIMode
import com.xjyzs.operator.utils.execute.UITreeTracker
import com.xjyzs.operator.utils.execute.UiJsExecutor
import com.xjyzs.operator.utils.execute.ensureAppsInit
import com.xjyzs.operator.utils.execute.formatObservationToolNote
import com.xjyzs.operator.utils.execute.getAppName
import com.xjyzs.operator.utils.execute.getCurrentPkg
import com.xjyzs.operator.utils.execute.getDefaultLauncherPackage
import com.xjyzs.operator.utils.execute.lastMarker
import com.xjyzs.operator.utils.execute.screenshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class RunningState { STOP, RUNNING, TAKE_OVER, CONNECTING }

val sharedOkHttpClient by lazy {
    androidx.startup.AppInitializer.getInstance(SharedState.appContext)
        .initializeComponent(okhttp3.internal.platform.PlatformInitializer::class.java)
    OkHttpClient.Builder().readTimeout(0, TimeUnit.SECONDS).build()
}
val sharedGson = Gson()

object AgentController {
    private const val MAX_STEPS = 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobRef = AtomicReference<Job?>(null)
    private val callRef = AtomicReference<Call?>(null)
    private val ctx get() = SharedState.appContext

    private val _state = MutableStateFlow(RunningState.STOP)
    val runningState: StateFlow<RunningState> = _state.asStateFlow()

    @Volatile
    private var sessionUsesVirtualDisplay: Boolean = true

    val uiTreeTracker = UITreeTracker()

    fun setState(s: RunningState) {
        _state.value = s
        RemoteBridge.runningState.value = s
    }

    private fun systemPrompt() = """UI Format:
- Coords: 0-999
- ?: clickable, no text
- States: sel=selected, ✓/☐=checked/unchecked, off=disabled, out=offscreen, hidden=covered
- scroll↓↑←→: more content in direction (swipe up to see below); views without it may still scroll
- Pink crosshair/arrow = last action

Rules:
- use `ui_js` to control the device
- Virtual screen (no home/multitasking): use launch to switch apps
- Input: keyboard/cursor may not appear; type directly after clicking field
- If UI unchanged: scroll, refresh, retry, or adjust coords; never repeat identical clicks
- Browser: prefer system browser unless specified
Today: ${LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd (EEE)", Locale.ENGLISH))}"""

    fun send(text: String, branchParentId: Long? = null) {
        if (jobRef.get()?.isActive == true) return
        sessionUsesVirtualDisplay = SharedState._usesVirtualDisplay.value
        setState(RunningState.CONNECTING)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runAgent(text, branchParentId)
            } finally {
                jobRef.compareAndSet(coroutineContext.job, null)
                if (_state.value == RunningState.CONNECTING || _state.value == RunningState.RUNNING) {
                    onCancelled()
                }
            }
        }
        jobRef.set(job)
        job.start()
    }

    fun stop() {
        val job = jobRef.get()
        if (job != null && job.isActive) {
            job.cancel()
            callRef.get()?.cancel()
        } else if (_state.value == RunningState.TAKE_OVER) {
            scope.launch { onCancelled() }
        }
    }

    suspend fun awaitStopped() {
        jobRef.get()?.join()
    }

    suspend fun stopAndWait() {
        val job = jobRef.get()
        if (job != null && job.isActive) {
            job.cancel()
            callRef.get()?.cancel()
            job.join()
        } else if (_state.value == RunningState.TAKE_OVER) {
            onCancelled()
        }
    }

    private suspend fun appendUserMessage(
        text: String,
        uiMode: UIMode = UIMode.FULL,
        returnScreenshot: Boolean = true,
        ruler: Boolean = false
    ) {
        ChatRepository.append(
            buildUserMessage(text, sessionUsesVirtualDisplay, uiMode, returnScreenshot, ruler)
        )
    }

    private suspend fun runAgent(text: String, branchParentId: Long? = null) {
        var preparedBranchWithoutAppend = false
        try {
            ModelConfigRepository.awaitLoaded()
            if (sessionUsesVirtualDisplay && InputControlUtils.displayId == -1) {
                InputControlUtils.init(ctx)
                InputControlUtils.createVirtualDisplay(
                    DisplayMetricsStore.width,
                    DisplayMetricsStore.height,
                    DisplayMetricsStore.densityDpi
                )
                if (InputControlUtils.displayId == -1) {
                    throw IllegalStateException(ctx.getString(R.string.virtual_display_creation_failed))
                }
            }
            if (branchParentId != null) {
                ChatRepository.prepareBranch(branchParentId)
                preparedBranchWithoutAppend = true
                UiJsExecutor.reset()
            } else {
                ChatRepository.removeTrailing { it.role == Role.USER }
            }
            lastMarker = null
            ActionFeedback.reset()
            uiTreeTracker.reset()
            FloatingWindowService.clearToasts()
            appendUserMessage(text, UIMode.FULL, returnScreenshot = true)
            preparedBranchWithoutAppend = false

            val targetSessionId = ChatRepository.currentSessionIdState.value
            repeat(MAX_STEPS) {
                val r = streamOnce(targetSessionId)
                cleanupImages()

                if (r.toolCalls.isEmpty()) {
                    onFinished(null)
                    return
                }

                val o = executeTools(r.toolCalls)
                when (o.kind) {
                    Kind.TAKE_OVER -> {
                        restoreIme()
                        setState(RunningState.TAKE_OVER)
                        NotificationUtils.hideTime()
                        NotificationUtils.update(
                            ctx,
                            ctx.getString(R.string.take_over),
                            ctx.getString(R.string.take_over)
                        )
                        return
                    }

                    Kind.FINISHED -> {
                        onFinished(o.message)
                        return
                    }

                    Kind.CONTINUE -> Unit
                }
                when {
                    o.needFallbackUserMessage -> appendUserMessage("", UIMode.AUTO)
                    o.observeScreenshots.isNotEmpty() -> ChatRepository.append(
                        ChatMessage(
                            role = Role.USER, text = "", inlineImages = o.observeScreenshots
                        )
                    )
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException || !currentCoroutineContext().isActive) {
                if (preparedBranchWithoutAppend) {
                    withContext(NonCancellable) { ChatRepository.restoreActiveBranch() }
                    onCancelled(removeTrailingUser = false)
                } else {
                    onCancelled()
                }
            } else {
                if (preparedBranchWithoutAppend) {
                    withContext(NonCancellable) { ChatRepository.restoreActiveBranch() }
                }
                handleError(e)
            }
        } finally {
            withContext(NonCancellable) { cleanupImages() }
        }
    }

    private suspend fun cleanupImages() {
        for (m in ChatRepository.messages.value) {
            if (m.role == Role.USER && m.inlineImages.isNotEmpty()) {
                ChatRepository.update(m.id) { it.copy(inlineImages = emptyList()) }
            }
        }
    }

    // 请求处理

    private class ToolCallAcc {
        var id = ""
        val fallbackId = "call_" + UUID.randomUUID().toString().take(8)
        var name = ""
        val args = StringBuilder()
        fun resolvedId() = id.ifEmpty { fallbackId }
    }

    private fun buildToolCalls(accs: Map<Int, ToolCallAcc>): List<ToolCall> =
        accs.values.filter { it.name.isNotEmpty() }.map {
            ToolCall(it.resolvedId(), it.name, it.args.toString().ifBlank { "{}" })
        }

    private class StreamResult(val toolCalls: List<ToolCall>)

    private fun buildBody(): String = sharedGson.toJson(buildMap {
        put("model", SharedState.model)
        put("messages", ChatRepository.messages.value.toApiMessages(systemPrompt()))
        put("tools", AgentTools.all)
        put("tool_choice", "auto")
        put("stream", true)
        put("stream_options", mapOf("include_usage" to true))
        SharedState.reasoningEffort?.takeIf { it.isNotBlank() }?.let { put("reasoning_effort", it) }
    })

    private suspend fun streamOnce(targetSessionId: Long): StreamResult {
        val body = buildBody().toRequestBody("application/json".toMediaTypeOrNull())
        val call = sharedOkHttpClient.newCall(
            Request.Builder().url(SharedState.apiUrl).post(body)
                .addHeader("Authorization", "Bearer ${SharedState.apiKey}").build()
        )
        callRef.set(call)

        val text = StringBuilder()
        val reasoningContent = StringBuilder()
        val accs = sortedMapOf<Int, ToolCallAcc>()
        var assistantId: Long? = null
        val requestStartTimeNs = System.nanoTime()
        var firstTokenTimeNs = 0L
        var turnCompletionTokens = 0L
        var turnPromptTokens = 0L
        var turnCachedTokens = 0L

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body.string().trim()
                    throw IOException(
                        if (errBody.isNotEmpty()) "HTTP ${response.code}: $errBody"
                        else "HTTP ${response.code} ${response.message}"
                    )
                }
                setState(RunningState.RUNNING)
                val reader = response.body.charStream().buffered()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val json = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull()
                        ?: continue

                    json.optObj("usage")?.let { usage ->
                        usage.optLong("completion_tokens")?.let { turnCompletionTokens = it }
                        usage.optLong("prompt_tokens")?.let { turnPromptTokens = it }
                        val cached = usage.optObj("prompt_tokens_details")?.optLong("cached_tokens")
                            ?: usage.optLong("prompt_cache_hit_tokens")
                        if (cached != null) turnCachedTokens = cached
                    }

                    val delta = json.optArr("choices")?.firstOrNull()
                        ?.takeIf { it.isJsonObject }?.asJsonObject?.optObj("delta") ?: continue

                    var updated = false

                    delta.optNonEmptyString("reasoning_content")?.let { piece ->
                        if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                        reasoningContent.append(piece)
                        updated = true
                    }

                    delta.optNonEmptyString("content")?.let { piece ->
                        if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                        text.append(piece)
                        updated = true
                    }

                    var toolUpdated = false
                    delta.optArr("tool_calls")?.forEach { e ->
                        if (!e.isJsonObject) return@forEach
                        val o = e.asJsonObject
                        val acc = accs.getOrPut(o.optLong("index")?.toInt() ?: 0) { ToolCallAcc() }
                        o.optNonEmptyString("id")?.let { tcId ->
                            if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                            acc.id = tcId
                        }
                        o.optObj("function")?.let { f ->
                            f.optNonEmptyString("name")?.let { fnName ->
                                if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                                if (acc.name.isEmpty()) {
                                    acc.name = fnName
                                    toolUpdated = true
                                }
                            }
                            f.optNonEmptyString("arguments")?.let { argsPiece ->
                                if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                                acc.args.append(argsPiece)
                                if (acc.name.isNotEmpty()) toolUpdated = true
                            }
                        }
                    }

                    if (updated || toolUpdated) {
                        val curReasoning = reasoningContent.toString().takeIf { it.isNotEmpty() }
                        val curCalls = buildToolCalls(accs)
                        val id = assistantId
                        if (id == null) {
                            assistantId = ChatRepository.append(
                                ChatMessage(
                                    role = Role.ASSISTANT,
                                    text = text.toString(),
                                    reasoningContent = curReasoning,
                                    toolCalls = curCalls,
                                    status = Status.STREAMING
                                )
                            ).id
                        } else {
                            ChatRepository.update(id) {
                                it.copy(
                                    text = text.toString(),
                                    reasoningContent = curReasoning,
                                    toolCalls = curCalls
                                )
                            }
                        }
                    }
                }
            }
        } finally {
            callRef.compareAndSet(call, null)
        }

        val streamEndTimeNs = System.nanoTime()
        val hasTtft = firstTokenTimeNs > 0L
        val ttftNs = if (hasTtft) (firstTokenTimeNs - requestStartTimeNs).coerceAtLeast(0L) else 0L
        val genDurationNs = if (hasTtft && turnCompletionTokens > 0L) {
            (streamEndTimeNs - firstTokenTimeNs).coerceAtLeast(1L)
        } else 0L
        if (turnCompletionTokens > 0L || turnPromptTokens > 0L || turnCachedTokens > 0L || hasTtft) {
            ChatRepository.recordSessionTokens(
                targetSessionId = targetSessionId,
                completionTokens = turnCompletionTokens,
                promptTokens = turnPromptTokens,
                cachedTokens = turnCachedTokens,
                generationDurationNs = genDurationNs,
                ttftNs = ttftNs,
                hasTtft = hasTtft
            )
        }

        val calls = buildToolCalls(accs)
        val finalReasoning = reasoningContent.toString().takeIf { it.isNotEmpty() }
        val id = assistantId
        when {
            id != null -> ChatRepository.update(id, persist = true) {
                it.copy(
                    reasoningContent = finalReasoning,
                    text = text.toString(),
                    toolCalls = calls,
                    status = Status.DONE
                )
            }

            calls.isNotEmpty() -> ChatRepository.append(
                ChatMessage(role = Role.ASSISTANT, toolCalls = calls)
            )
        }
        return StreamResult(calls)
    }

    // 工具

    private const val DEFAULT_TOOL_RESULT = "ok"

    private class ToolResultHolder(initial: String = DEFAULT_TOOL_RESULT) {
        private val lock = Any()
        private var result: String = initial
        private var hasRecorded = false
        private var closed = false

        private inline fun mutate(block: () -> Unit) {
            synchronized(lock) {
                if (!closed) {
                    block()
                    hasRecorded = true
                }
            }
        }

        fun get(): String = synchronized(lock) { result }
        fun set(value: String) = mutate { result = value }
        fun update(transform: (String) -> String) = mutate { result = transform(result) }

        fun appendNote(note: String) {
            if (note.isNotBlank()) mutate {
                result = if (result.isBlank()) note else "$result\n$note"
            }
        }

        fun recordNote(note: String) {
            if (note.isNotBlank()) mutate {
                result =
                    if (!hasRecorded && result == DEFAULT_TOOL_RESULT) note else "$result\n$note"
            }
        }

        fun closeAndGet(): String = synchronized(lock) {
            closed = true
            result
        }
    }

    private val activeToolResult = AtomicReference<ToolResultHolder?>(null)

    fun setToolResult(result: String) {
        activeToolResult.get()?.set(result)
    }

    fun updateToolResult(transform: (String) -> String) {
        activeToolResult.get()?.update(transform)
    }

    fun appendToolNote(note: String) {
        activeToolResult.get()?.appendNote(note)
    }

    fun recordToolNote(note: String) {
        activeToolResult.get()?.recordNote(note)
    }

    fun getToolResult(): String? = activeToolResult.get()?.get()

    internal suspend fun withToolResult(block: suspend () -> Unit): String {
        val holder = ToolResultHolder(DEFAULT_TOOL_RESULT)
        val prev = activeToolResult.getAndSet(holder)
        return try {
            block()
            holder.closeAndGet()
        } finally {
            holder.closeAndGet()
            activeToolResult.compareAndSet(holder, prev)
        }
    }

    private enum class Kind { CONTINUE, TAKE_OVER, FINISHED }

    private class ToolOutcome(
        val kind: Kind,
        val message: String = "",
        val needFallbackUserMessage: Boolean = false,
        val observeScreenshots: List<InlineImageItem> = emptyList()
    )

    private fun toolMsg(callId: String, result: String) =
        ChatMessage(role = Role.TOOL, text = result, toolCallId = callId)

    private fun formatToolException(e: Exception): String {
        val msg = e.message?.trim().orEmpty()
        if (msg.isEmpty()) return "Error: ${e::class.simpleName ?: "execution failed"}"
        val hasJsPrefix = JS_ERROR_PREFIXES.any { msg.startsWith(it) }
        return if (hasJsPrefix) msg else "Error: $msg"
    }

    private suspend fun executeTools(calls: List<ToolCall>): ToolOutcome {
        lastMarker = null
        val answered = mutableSetOf<String>()
        var outcome = ToolOutcome(Kind.CONTINUE)
        var needFallbackUserMessage = false
        var observeUsed = false
        val collectedImages = mutableListOf<InlineImageItem>()

        try {
            for (c in calls) {
                currentCoroutineContext().ensureActive()
                val args =
                    runCatching { JsonParser.parseString(c.arguments).asJsonObject }.getOrNull()
                val result = when {
                    args == null -> "SyntaxError: tool arguments must be valid JSON"

                    c.name == "finish" -> {
                        outcome = ToolOutcome(Kind.FINISHED, args.optString("message").orEmpty())
                        DEFAULT_TOOL_RESULT
                    }

                    c.name == "take_over" -> {
                        outcome = ToolOutcome(Kind.TAKE_OVER)
                        "Human takeover requested"
                    }

                    c.name == "ui_js" -> {
                        val code = args.optString("code")
                        if (code == null) {
                            needFallbackUserMessage = true
                            "TypeError: ui_js(): missing required argument 'code'"
                        } else {
                            try {
                                val vd = resolveVirtualDisplayId(sessionUsesVirtualDisplay)
                                withToolResult {
                                    val eo = UiJsExecutor.execute(
                                        code = code, driver = DeviceUiActionDriver(
                                            ctx, vd, sessionUsesVirtualDisplay
                                        )
                                    )
                                    val toolNote = eo.formatForModel()
                                    if (toolNote.isNotEmpty()) recordToolNote(toolNote)

                                    if (eo.screenshots.isNotEmpty()) {
                                        collectedImages.addAll(eo.screenshots)
                                        observeUsed = true
                                    }

                                    if (eo.observeCalled) {
                                        observeUsed = true
                                        needFallbackUserMessage = false
                                    } else if (observeUsed) {
                                        val captured =
                                            captureScreenObservation(sessionUsesVirtualDisplay)
                                        if (captured.image != null) collectedImages += captured.image
                                        val note = formatObservationToolNote(
                                            captured.uiText, captured.image != null
                                        )
                                        if (note.isNotEmpty()) recordToolNote(note)
                                        needFallbackUserMessage = false
                                    } else {
                                        needFallbackUserMessage = true
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                needFallbackUserMessage = true
                                formatToolException(e)
                            }
                        }
                    }

                    else -> "ReferenceError: unknown tool '${c.name}'"
                }
                ChatRepository.append(toolMsg(c.id, result))
                answered += c.id
                if (outcome.kind != Kind.CONTINUE) break
            }
        } finally {
            val missing = calls.filter { it.id !in answered }
            if (missing.isNotEmpty()) withContext(NonCancellable) {
                missing.forEach { ChatRepository.append(toolMsg(it.id, "skipped")) }
            }
        }
        return ToolOutcome(
            kind = outcome.kind,
            message = outcome.message,
            needFallbackUserMessage = needFallbackUserMessage && !observeUsed,
            observeScreenshots = collectedImages
        )
    }

    private suspend fun restoreIme() {
        if (!sessionUsesVirtualDisplay && SharedState.ime.isNotBlank()) {
            ShellExecutor.getInstance().execute("ime set ${SharedState.ime}")
        }
    }

    private fun resetTouchThrough() {
        SharedState.disableTouchThrough()
        ctx.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH").setPackage(ctx.packageName))
    }

    private suspend fun onFinished(message: String?) {
        restoreIme()
        resetTouchThrough()
        setState(RunningState.STOP)
        NotificationUtils.hideTime()
        NotificationUtils.update(
            ctx, ctx.getString(R.string.completed), ctx.getString(R.string.completed)
        )
        if (message != null) {
            val nm = ctx.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                System.currentTimeMillis().toInt(),
                NotificationCompat.Builder(ctx, "finish")
                    .setContentTitle(ctx.getString(R.string.task_completed_title))
                    .setContentText(message).setSmallIcon(R.drawable.icon).build()
            )
        }
    }

    private suspend fun onCancelled(removeTrailingUser: Boolean = true) =
        withContext(NonCancellable) {
            ChatRepository.settle(Status.CANCELLED)
            if (removeTrailingUser) {
                ChatRepository.removeTrailing(restoreSiblingIfEmpty = true) { it.role == Role.USER }
            }
            restoreIme()
            resetTouchThrough()
            setState(RunningState.STOP)
            NotificationUtils.hideTime()
            NotificationUtils.update(
                ctx, ctx.getString(R.string.cancelled), ctx.getString(R.string.cancelled)
            )
            ctx.sendBroadcast(Intent("ACTION_SHOW_FLOATING").setPackage(ctx.packageName))
        }

    private suspend fun handleError(e: Exception) = withContext(NonCancellable) {
        ChatRepository.settle(Status.ERROR)
        resetTouchThrough()
        setState(RunningState.STOP)
        NotificationUtils.hideTime()
        NotificationUtils.update(ctx, ctx.getString(R.string.error), ctx.getString(R.string.error))
        val detail = if (e.message?.contains("but no scheme was found") == true) {
            ctx.getString(R.string.api_config_error)
        } else {
            e.message?.takeIf { it.isNotBlank() } ?: e.toString()
        }
        val intent = Intent(ctx, DialogActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("title", ctx.getString(R.string.error_title))
            putExtra("text", detail)
        }
        ctx.startActivity(intent)
    }

    private val JS_ERROR_PREFIXES = listOf(
        "Error:", "TypeError:", "RangeError:", "ReferenceError:", "SyntaxError:"
    )
}

// JsonObject

private fun JsonObject.optString(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString

private fun JsonObject.optNonEmptyString(key: String): String? =
    optString(key)?.takeIf { it.isNotEmpty() }

private fun JsonObject.optLong(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asLong

private fun JsonObject.optObj(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.optArr(key: String): JsonArray? =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray

// 屏幕状态采集

internal fun resolveVirtualDisplayId(usesVirtualDisplay: Boolean): Int? = if (usesVirtualDisplay) {
    InputControlUtils.displayId.takeIf { it != -1 } ?: throw IllegalStateException(
        SharedState.appContext.getString(R.string.virtual_display_unavailable)
    )
} else null

internal fun formatScreenLayout(
    warning: String = "", appName: String, layout: String, toasts: List<String> = emptyList()
): String = buildString {
    append("<ui>\n")
    append(warning)
    append("App:").append(appName).append('\n')
    for (toast in toasts) {
        append("[Toast]").append(toast).append('\n')
    }
    append(layout)
    append("\n</ui>")
}

internal data class ScreenCaptureResult(
    val uiText: String, val image: InlineImageItem?, val accessibilityReadable: Boolean
)

internal suspend fun captureLayoutAndScreenshot(
    uiMode: UIMode,
    returnScreenshot: Boolean,
    fetchLayout: suspend () -> CapturedLayout,
    fetchScreenshot: suspend () -> String
): Pair<CapturedLayout?, String> {
    val captured = if (uiMode != UIMode.NONE) fetchLayout() else null
    val base64 = if (returnScreenshot) fetchScreenshot() else ""
    return captured to base64
}

internal suspend fun captureScreenObservation(
    usesVirtualDisplay: Boolean = SharedState._usesVirtualDisplay.value,
    uiMode: UIMode = UIMode.AUTO,
    returnScreenshot: Boolean = true,
    ruler: Boolean = false
): ScreenCaptureResult {
    val marker = lastMarker
    lastMarker = null
    val virtualDisplayId = resolveVirtualDisplayId(usesVirtualDisplay)
    val initialPkg = getCurrentPkg(virtualDisplayId)
    CPUFreq.waitForPageStable(packageName = initialPkg)
    val currentAppPackageName = getCurrentPkg(virtualDisplayId)
    ensureAppsInit(SharedState.appContext)
    val currentHomePackage = getDefaultLauncherPackage(context = SharedState.appContext)
    val currentApp = getAppName(currentAppPackageName)

    if (currentAppPackageName == "com.xjyzs.operator" || currentAppPackageName == currentHomePackage) {
        if (uiMode != UIMode.NONE) {
            AgentController.uiTreeTracker.reset()
        }
        ActionFeedback.analyze(null, null)
        val toasts = FloatingWindowService.consumeToasts()
        val uiText = if (uiMode == UIMode.NONE) "" else formatScreenLayout(
            appName = "no app started", layout = MESSAGE_USING_LAUNCH, toasts = toasts
        )
        return ScreenCaptureResult(uiText = uiText, image = null, accessibilityReadable = true)
    }

    val (captured, base64) = captureLayoutAndScreenshot(
        uiMode = uiMode,
        returnScreenshot = returnScreenshot,
        fetchLayout = {
            withContext(Dispatchers.IO) {
                FloatingWindowService.getRawLayout(virtualDisplayId, currentAppPackageName)
            }
        },
        fetchScreenshot = {
            screenshot(virtualDisplayId)
        }
    )

    val layoutText = if (captured != null) {
        AgentController.uiTreeTracker.format(captured, currentAppPackageName, uiMode)
    } else ""
    val accessibilityReadable = captured?.accessibilityReadable ?: true
    val toasts = FloatingWindowService.consumeToasts()
    val curImage = base64.takeIf { it.isNotEmpty() }
    val warning = ActionFeedback.analyze(curImage, marker)

    val uiText = if (uiMode == UIMode.NONE) "" else formatScreenLayout(
        warning = warning, appName = currentApp, layout = layoutText, toasts = toasts
    )
    val imageItem =
        curImage?.let { InlineImageItem(dataUrl = it, marker = marker, drawRuler = ruler) }
    return ScreenCaptureResult(
        uiText = uiText, image = imageItem, accessibilityReadable = accessibilityReadable
    )
}

suspend fun buildUserMessage(
    text: String,
    usesVirtualDisplay: Boolean = SharedState._usesVirtualDisplay.value,
    uiMode: UIMode = UIMode.FULL,
    returnScreenshot: Boolean = true,
    ruler: Boolean = false
): ChatMessage {
    val captured = captureScreenObservation(
        usesVirtualDisplay = usesVirtualDisplay,
        uiMode = uiMode,
        returnScreenshot = returnScreenshot,
        ruler = ruler
    )
    val userText =
        (if (text.isNotEmpty()) "<user_task>\n$text\n</user_task>\n" else "") + captured.uiText
    return ChatMessage(
        role = Role.USER,
        text = userText,
        inlineImages = listOfNotNull(captured.image),
        accessibilityReadable = captured.accessibilityReadable
    )
}