package com.xjyzs.operator.utils

import android.app.NotificationManager
import android.content.Context.NOTIFICATION_SERVICE
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xjyzs.operator.DialogActivity
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.R
import com.xjyzs.operator.RemoteBridge
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.ChatRepository
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ImageMarker
import com.xjyzs.operator.utils.data.ModelConfigRepository
import com.xjyzs.operator.utils.data.Role
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.data.Status
import com.xjyzs.operator.utils.data.ToolCall
import com.xjyzs.operator.utils.data.toApiMessages
import com.xjyzs.operator.utils.execute.ActionFeedback
import com.xjyzs.operator.utils.execute.AgentTools
import com.xjyzs.operator.utils.execute.CPUFreq
import com.xjyzs.operator.utils.execute.MIN_DELAY_TIME_MILLISECOND
import com.xjyzs.operator.utils.execute.SHORT_DELAY_TIME_MILLISECOND
import com.xjyzs.operator.utils.execute.ShellExecutor
import com.xjyzs.operator.utils.execute.back
import com.xjyzs.operator.utils.execute.doubleTap
import com.xjyzs.operator.utils.execute.ensureAppsInit
import com.xjyzs.operator.utils.execute.enter
import com.xjyzs.operator.utils.execute.getAppName
import com.xjyzs.operator.utils.execute.getCurrentPkg
import com.xjyzs.operator.utils.execute.getDefaultLauncherPackage
import com.xjyzs.operator.utils.execute.lastMarker
import com.xjyzs.operator.utils.execute.longPress
import com.xjyzs.operator.utils.execute.openUrl
import com.xjyzs.operator.utils.execute.screenshot
import com.xjyzs.operator.utils.execute.swipe
import com.xjyzs.operator.utils.execute.swipeUntil
import com.xjyzs.operator.utils.execute.tap
import com.xjyzs.operator.utils.execute.type
import com.xjyzs.operator.utils.execute.wait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

enum class RunningState { STOP, RUNNING, TAKE_OVER, CONNECTING }

val sharedOkHttpClient by lazy {
    androidx.startup.AppInitializer.getInstance(SharedState.appContext)
        .initializeComponent(okhttp3.internal.platform.PlatformInitializer::class.java)
    OkHttpClient.Builder().readTimeout(0, TimeUnit.SECONDS).build()
}
val sharedGson = Gson()

object AgentController {
    private const val MAX_STEPS = 1000 // 最大步数，防止出错时死循环
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobRef = AtomicReference<Job?>(null)
    private val callRef = AtomicReference<Call?>(null)
    private val ctx get() = SharedState.appContext

    private val _state = MutableStateFlow(RunningState.STOP)
    val runningState: StateFlow<RunningState> = _state.asStateFlow()

    @Volatile
    private var sessionUsesVirtualDisplay: Boolean = true

    fun setState(s: RunningState) {
        _state.value = s
        RemoteBridge.runningState.value = s
    }

    private fun systemPrompt() = """你是移动端GUI自动化专家,请根据用户指令与屏幕信息操作设备完成任务
元素格式:[类型]文字 {状态} (x,y),坐标为0-999的归一化屏幕坐标
?表示可点击但无文字线索,请结合截图判断
#xxx是控件id名,可作为用途线索
状态:sel已选中,✓/☐勾选/未勾选,off禁用,edit输入框,empty输入框为空
scroll↓表示下方还有内容,↑表示上方还有内容,←→同理(要看下方内容需向上滑动)
没有scroll标记不代表一定不能滑动
屏幕上的品红准星或长箭头是你上次的操作,你可以据此判断上次是否点歪并修正
若界面无变化,优先尝试滑动刷新、重试或调整坐标,避免在同一位置重复无效操作
输入框:手机可能不显示输入法,点击输入框后,可以直接输入文字,无需等待竖线或键盘出现
浏览器:除非用户明确要求,否则优先使用系统浏览器
你可以在单轮回复中多次调用工具,系统会按顺序依次调用工具
启动应用:优先使用launch打开App
今天的日期是${
        LocalDate.now().format(
            DateTimeFormatter.ofPattern(
                "yyyy年MM月dd日EEEE", Locale.CHINA
            )
        )
    }"""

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
            scope.launch {
                onCancelled()
            }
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

    private suspend fun appendUserMessage(text: String) {
        val msg = buildUserMessage(text, sessionUsesVirtualDisplay)
        ChatRepository.append(msg)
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
            } else {
                ChatRepository.removeTrailing { it.role == Role.USER } // 上次出错/取消遗留的末尾 user
            }
            lastMarker = null
            ActionFeedback.reset()
            FloatingWindowService.clearToasts()
            appendUserMessage(text)
            preparedBranchWithoutAppend = false
            val targetSessionId = ChatRepository.currentSessionIdState.value
            repeat(MAX_STEPS) {
                val r = streamOnce(targetSessionId)
                cleanupImages()

                // 未调用工具即视为完成
                if (r.toolCalls.isEmpty()) {
                    onFinished(null); return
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
                        onFinished(o.message); return
                    }

                    Kind.CONTINUE -> Unit
                }
                appendUserMessage("") // 附最新截图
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
        }
    }

    private suspend fun cleanupImages() {
        val users = ChatRepository.messages.value.filter { it.role == Role.USER }
        val keepIds = users.takeLast(2).mapTo(HashSet()) { it.id }

        for (m in users) {
            if (m.inlineImage == null || m.id in keepIds) continue
            ChatRepository.update(m.id) { it.copy(inlineImage = null, imageMarker = null) }
        }
    }

    // 单轮流式请求处理
    private class ToolCallAcc {
        var id = ""
        val fallbackId = "call_" + UUID.randomUUID().toString().take(8)
        var name = ""
        val args = StringBuilder()
        fun resolvedId() = id.ifEmpty { fallbackId }
    }

    private class StreamResult(val toolCalls: List<ToolCall>)

    private fun buildBody(): String = sharedGson.toJson(
        buildMap {
            put("model", SharedState.model)
            put("messages", ChatRepository.messages.value.toApiMessages(systemPrompt()))
            put("tools", AgentTools.all)
            put("tool_choice", "auto")
            put("stream", true)
            put("stream_options", mapOf("include_usage" to true))
            SharedState.reasoningEffort?.takeIf { it.isNotBlank() }?.let { effort ->
                put("reasoning_effort", effort)
            }
        }
    )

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
                if (!response.isSuccessful) throw IOException(response.body.string())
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

                    runCatching {
                        val usage = json.getAsJsonObject("usage")?.takeIf { !it.isJsonNull }
                        if (usage != null) {
                            usage.get("completion_tokens")?.takeIf { it.isJsonPrimitive }?.asLong
                                ?.let { turnCompletionTokens = it }
                            usage.get("prompt_tokens")?.takeIf { it.isJsonPrimitive }?.asLong
                                ?.let { turnPromptTokens = it }
                            val details = usage.getAsJsonObject("prompt_tokens_details")
                                ?.takeIf { !it.isJsonNull }
                            val cached = details?.get("cached_tokens")
                                ?.takeIf { it.isJsonPrimitive }?.asLong
                                ?: usage.get("prompt_cache_hit_tokens")
                                    ?.takeIf { it.isJsonPrimitive }?.asLong
                            if (cached != null) turnCachedTokens = cached
                        }
                    }

                    val delta = json.getAsJsonArray("choices")
                        ?.firstOrNull()?.asJsonObject?.getAsJsonObject("delta") ?: continue

                    var updated = false

                    val reasoningPiece = delta.get("reasoning_content")
                        ?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }
                    if (reasoningPiece != null) {
                        if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                        reasoningContent.append(reasoningPiece)
                        updated = true
                    }

                    val contentPiece = delta.get("content")
                        ?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }
                    if (contentPiece != null) {
                        if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                        text.append(contentPiece)
                        updated = true
                    }

                    var toolUpdated = false
                    delta.getAsJsonArray("tool_calls")?.forEach { e ->
                        val o = e.asJsonObject
                        val acc = accs.getOrPut(o.get("index")?.asInt ?: 0) { ToolCallAcc() }
                        val tcId = o.get("id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }
                        if (tcId != null) {
                            if (firstTokenTimeNs == 0L) firstTokenTimeNs = System.nanoTime()
                            acc.id = tcId
                        }
                        o.getAsJsonObject("function")?.let { f ->
                            f.get("name")?.takeIf { !it.isJsonNull }?.asString?.let { fnName ->
                                if (firstTokenTimeNs == 0L && fnName.isNotEmpty()) {
                                    firstTokenTimeNs = System.nanoTime()
                                }
                                if (acc.name.isEmpty() && fnName.isNotEmpty()) {
                                    acc.name = fnName
                                    toolUpdated = true
                                }
                            }
                            f.get("arguments")
                                ?.takeIf { !it.isJsonNull }?.asString?.let { argsPiece ->
                                    if (firstTokenTimeNs == 0L && argsPiece.isNotEmpty()) {
                                        firstTokenTimeNs = System.nanoTime()
                                    }
                                    if (argsPiece.isNotEmpty()) {
                                        acc.args.append(argsPiece)
                                        if (acc.name.isNotEmpty()) toolUpdated = true
                                    }
                                }
                        }
                    }

                    if (updated || toolUpdated) {
                        val curReasoning = reasoningContent.toString().takeIf { it.isNotEmpty() }
                        val curCalls = accs.values.filter { it.name.isNotEmpty() }.map {
                            ToolCall(
                                it.resolvedId(),
                                it.name,
                                it.args.toString().ifBlank { "{}" }
                            )
                        }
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

        val calls = accs.values.filter { it.name.isNotEmpty() }.map {
            ToolCall(
                it.resolvedId(),
                it.name,
                it.args.toString().ifBlank { "{}" })
        }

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

    // 工具执行
    private const val DEFAULT_TOOL_RESULT = "ok"

    private class ToolResultHolder(initial: String = DEFAULT_TOOL_RESULT) {
        private val lock = Any()
        private var result: String = initial
        private var closed = false

        fun get(): String = synchronized(lock) { result }

        fun set(value: String) {
            synchronized(lock) {
                if (!closed) result = value
            }
        }

        fun update(transform: (String) -> String) {
            synchronized(lock) {
                if (!closed) result = transform(result)
            }
        }

        fun appendNote(note: String) {
            if (note.isBlank()) return
            synchronized(lock) {
                if (!closed) {
                    result = if (result.isBlank()) note else "$result\n$note"
                }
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
    private class ToolOutcome(val kind: Kind, val message: String = "")

    private fun toolMsg(callId: String, result: String) =
        ChatMessage(role = Role.TOOL, text = result, toolCallId = callId)

    private suspend fun executeTools(calls: List<ToolCall>): ToolOutcome {
        lastMarker = null
        val answered = mutableSetOf<String>()
        var outcome = ToolOutcome(Kind.CONTINUE)
        try {
            for (c in calls) {
                currentCoroutineContext().ensureActive()
                val args =
                    runCatching { JsonParser.parseString(c.arguments).asJsonObject }.getOrNull()
                val result = when {
                    args == null -> "error:arguments不是合法JSON"
                    c.name == "finish" -> {
                        outcome =
                            ToolOutcome(Kind.FINISHED, args.get("message")?.asString ?: ""); DEFAULT_TOOL_RESULT
                    }

                    c.name == "take_over" -> {
                        outcome = ToolOutcome(Kind.TAKE_OVER)
                        "已请求人类接管"
                    }

                    else -> try {
                        val vd = if (sessionUsesVirtualDisplay) {
                            InputControlUtils.displayId.takeIf { it != -1 }
                                ?: throw IllegalStateException("虚拟屏不可用")
                        } else null
                        withToolResult {
                            runTool(c.name, args, vd)
                            delay(MIN_DELAY_TIME_MILLISECOND.milliseconds)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "error:${e.message}"
                    }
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
        return outcome
    }

    private suspend fun runTool(name: String, a: JsonObject, displayId: Int?) {
        val intent = a["intent"]
        if (intent != null) NotificationUtils.update(ctx, title = intent.asString)
        when (name) {
            "tap" -> tap(ctx, a["x"].asFloat, a["y"].asFloat, displayId)
            "swipe" -> swipe(
                ctx, a["x1"].asFloat, a["y1"].asFloat, a["x2"].asFloat, a["y2"].asFloat, displayId
            )

            "tap_type_and_enter" -> {
                tap(ctx, a["x"].asFloat, a["y"].asFloat, displayId)
                CPUFreq.waitForPageStable(packageName = getCurrentPkg(displayId))
                type(a["text"].asString, displayId)
                CPUFreq.waitForPageStable(packageName = getCurrentPkg(displayId))
                enter(displayId)
            }

            "swipe_until" -> {
                swipeUntil(
                    ctx,
                    a["x1"].asFloat,
                    a["y1"].asFloat,
                    a["x2"].asFloat,
                    a["y2"].asFloat,
                    a["text"].asString,
                    a["max_swipes"].asInt,
                    displayId
                )
            }

            "type" -> type(a["text"].asString, displayId)
            "enter" -> enter(displayId)
            "launch" -> com.xjyzs.operator.utils.execute.launch(a["app"].asString, displayId)
            "open_url"-> openUrl(a["url"].asString, displayId)
            "back" -> back(displayId)
            "wait" -> wait(a["seconds"].asFloat)
            "long_press" -> longPress(ctx, a["x"].asFloat, a["y"].asFloat,a["seconds"].asFloat, displayId)
            "double_tap" -> doubleTap(ctx, a["x"].asFloat, a["y"].asFloat, displayId)
            else -> throw IllegalArgumentException("unknown tool: $name")
        }
    }

    private suspend fun restoreIme() {
        if (!sessionUsesVirtualDisplay && SharedState.ime.isNotBlank()) ShellExecutor.getInstance()
            .execute("ime set ${SharedState.ime}")
    }

    private suspend fun onFinished(message: String?) {
        restoreIme()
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
            setState(RunningState.STOP)
            NotificationUtils.hideTime()
            NotificationUtils.update(
                ctx, ctx.getString(R.string.cancelled), ctx.getString(R.string.cancelled)
            )
            ctx.sendBroadcast(Intent("ACTION_SHOW_FLOATING"))
        }

    private suspend fun handleError(e: Exception) = withContext(NonCancellable) {
        ChatRepository.settle(Status.ERROR)
        setState(RunningState.STOP)
        NotificationUtils.hideTime()
        NotificationUtils.update(ctx, ctx.getString(R.string.error), ctx.getString(R.string.error))
        val intent = Intent(ctx, DialogActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("title", ctx.getString(R.string.error_title))
            putExtra(
                "text",
                if (e.message?.contains("but no scheme was found") == true) ctx.getString(R.string.api_config_error)
                else e.message
            )
        }
        ctx.startActivity(intent)
    }
}

data class LayoutResp(
    val layout: String, val accessibilityReadable: Boolean
)

internal fun formatScreenLayout(
    warning: String = "",
    appName: String,
    layout: String,
    toasts: List<String> = emptyList()
): String = buildString {
    append("<screen_layout>\n")
    append(warning)
    append("App:").append(appName).append('\n')
    for (toast in toasts) {
        append("[Toast]").append(toast).append('\n')
    }
    append(layout)
    append("\n</screen_layout>")
}

suspend fun buildUserMessage(
    text: String, usesVirtualDisplay: Boolean = SharedState._usesVirtualDisplay.value
): ChatMessage {
    val prevImage = ChatRepository.messages.value.lastOrNull { it.role == Role.USER }?.inlineImage
    val marker = lastMarker
    lastMarker = null
    val virtualDisplayId = if (usesVirtualDisplay) {
        InputControlUtils.displayId.takeIf { it != -1 }
            ?: throw IllegalStateException(SharedState.appContext.getString(R.string.virtual_display_unavailable))
    } else null
    val currentAppPackageName = getCurrentPkg(virtualDisplayId)
    CPUFreq.waitForPageStable(packageName = currentAppPackageName)
    ensureAppsInit(SharedState.appContext)
    val currentHomePackage = getDefaultLauncherPackage(context = SharedState.appContext)
    val currentApp = getAppName(currentAppPackageName)
    if (currentAppPackageName == "com.xjyzs.operator" || currentAppPackageName == currentHomePackage) {
        val toasts = FloatingWindowService.consumeToasts()
        val userText =
            (if (text.isNotEmpty()) "<user_task>\n$text\n</user_task>\n" else "") +
                formatScreenLayout(
                    appName = "系统桌面",
                    layout = "请先用launch启动应用",
                    toasts = toasts
                )
        return ChatMessage(
            role = Role.USER,
            text = userText,
            inlineImage = null,
            imageMarker = null,
            accessibilityReadable = true
        )
    } else {
        val (layout, base64) = coroutineScope {
            val layoutDeferred = async(Dispatchers.IO) {
                FloatingWindowService.getLayout(virtualDisplayId, currentAppPackageName)
            }
            val screenshotDeferred = async(Dispatchers.Default) {
                screenshot(virtualDisplayId)
            }
            Pair(layoutDeferred.await(), screenshotDeferred.await())
        }

        val toasts = FloatingWindowService.consumeToasts()
        val curImage = base64.takeIf { it.isNotEmpty() }
        val warning = ActionFeedback.analyze(prevImage, curImage, marker)

        val userText =
            (if (text.isNotEmpty()) "<user_task>\n$text\n</user_task>\n" else "") +
                formatScreenLayout(
                    warning = warning,
                    appName = currentApp,
                    layout = layout.layout,
                    toasts = toasts
                )
        return ChatMessage(
            role = Role.USER,
            text = userText,
            inlineImage = curImage,
            imageMarker = if (curImage != null) marker else null,
            accessibilityReadable = layout.accessibilityReadable
        )
    }
}
