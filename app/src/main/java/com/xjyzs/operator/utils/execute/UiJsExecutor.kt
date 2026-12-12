package com.xjyzs.operator.utils.execute

import android.content.Context
import android.view.KeyEvent
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.R
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.NotificationUtils
import com.xjyzs.operator.utils.captureScreenObservation
import com.xjyzs.operator.utils.data.InlineImageItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong
import kotlin.random.Random.Default.nextLong
import kotlin.time.Duration.Companion.milliseconds

data class ObservationSpec(
    val uiMode: UIMode = UIMode.AUTO,
    val returnScreenshot: Boolean = true,
    val ruler: Boolean = false
)

data class ObservationResult(
    val uiText: String, val screenshot: InlineImageItem? = null
)

data class JsExecutionOutcome(
    val observeCalled: Boolean,
    val screenshots: List<InlineImageItem>,
    val actions: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val returnValue: String? = null,
    val error: String? = null
) {
    fun formatForModel(): String = buildString {
        if (error != null) {
            appendLine("error: $error")
            if (actions.isNotEmpty()) {
                appendLine("executed:")
                actions.forEach { act -> appendLine("- $act") }
            }
            if (logs.isNotEmpty()) {
                appendLine("logs:")
                logs.forEach { appendLine(it) }
            }
        } else {
            if (logs.isNotEmpty()) logs.forEach { appendLine(it) }
            if (returnValue != null) appendLine("return: $returnValue")
        }
    }.trim()
}

interface UiActionDriver {
    suspend fun waitForPageStable() {}
    suspend fun resolveNodeTarget(id: Int, refresh: Boolean = true): ResolvedNode

    suspend fun findNodeId(query: String, exact: Boolean = false): Int?
    suspend fun findNodeIds(query: String, exact: Boolean = false): List<Int>
    fun onTap(nodeText: String) {}
    fun onTap() {}
    suspend fun tap(x: Float, y: Float)
    suspend fun longPress(x: Float, y: Float, holdSec: Float)
    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, overrideDurationMs: Long? = null)
    suspend fun swipeUntil(
        x1: Float, y1: Float, x2: Float, y2: Float, keyword: String, maxSwipes: Int
    ): Boolean

    suspend fun swipeToEdge(
        x1: Float, y1: Float, x2: Float, y2: Float, maxSwipes: Int
    ): Boolean

    suspend fun type(text: String, clear: Boolean = true)
    suspend fun key(keyCodes: IntArray)
    suspend fun key(keyCodes: IntArray, rawKeys: String) = key(keyCodes)
    suspend fun launch(app: String)
    suspend fun forceStop(app: String)
    suspend fun openUrl(url: String)
    suspend fun getClipboard(): String
    suspend fun setClipboard(text: String)
    suspend fun wait(seconds: Float, untilText: String?): Boolean
    suspend fun observe(spec: ObservationSpec): ObservationResult
}

class DeviceUiActionDriver(
    private val ctx: Context,
    private val displayId: Int?,
    private val usesVirtualDisplay: Boolean = displayId != null
) : UiActionDriver {
    override suspend fun waitForPageStable() {
        CPUFreq.waitForPageStable(packageName = getCurrentPkgOrNull(displayId).orEmpty())
    }

    override fun onTap(nodeText: String) {
        NotificationUtils.update(
            ctx, title = ctx.getString(R.string.notification_tap_node, nodeText)
        )
    }

    override fun onTap() {
        NotificationUtils.update(
            ctx, title = ctx.getString(R.string.notification_tap)
        )
    }

    override suspend fun resolveNodeTarget(id: Int, refresh: Boolean): ResolvedNode {
        if (AgentController.uiTreeTracker.resolveTargetDetail(id) == null) {
            uiError(
                "tapNode",
                "Node #$id not found in current <ui>",
                "Check visible node IDs or call ui.observe()."
            )
        }
        val target = if (refresh) {
            val pkg = getCurrentPkg(displayId)
            val raw = withContext(Dispatchers.IO) {
                FloatingWindowService.getRawLayout(displayId, pkg)
            }
            AgentController.uiTreeTracker.resolveLiveTarget(id, raw, pkg)
        } else {
            AgentController.uiTreeTracker.resolveTargetDetail(id)
        }
        return target ?: uiError(
            "tapNode",
            "Node #$id not found in current <ui>",
            "Check visible node IDs or call ui.observe()."
        )
    }

    private suspend fun refreshLiveUiTree() {
        val currentAppPackageName = getCurrentPkgOrNull(displayId)
        ensureAppsInit(ctx)
        val currentHomePackage = getDefaultLauncherPackage(context = ctx)
        if (currentAppPackageName == null || currentAppPackageName == "com.xjyzs.operator" || currentAppPackageName == currentHomePackage) {
            AgentController.uiTreeTracker.reset()
            return
        }
        val raw = withContext(Dispatchers.IO) {
            FloatingWindowService.getRawLayout(displayId, currentAppPackageName)
        }
        AgentController.uiTreeTracker.refresh(raw, currentAppPackageName)
    }

    override suspend fun findNodeId(query: String, exact: Boolean): Int? {
        refreshLiveUiTree()
        return AgentController.uiTreeTracker.findTargetId(query, exact)
    }

    override suspend fun findNodeIds(query: String, exact: Boolean): List<Int> {
        refreshLiveUiTree()
        return AgentController.uiTreeTracker.findTargetIds(query, exact)
    }

    override suspend fun tap(x: Float, y: Float) = tap(x, y, displayId)
    override suspend fun longPress(x: Float, y: Float, holdSec: Float) =
        longPress(x, y, holdSec, displayId)

    override suspend fun swipe(
        x1: Float, y1: Float, x2: Float, y2: Float, overrideDurationMs: Long?
    ) = swipe(x1, y1, x2, y2, displayId, overrideDurationMs)

    override suspend fun swipeUntil(
        x1: Float, y1: Float, x2: Float, y2: Float, keyword: String, maxSwipes: Int
    ): Boolean = swipeUntil(x1, y1, x2, y2, keyword, maxSwipes, displayId)

    override suspend fun swipeToEdge(
        x1: Float, y1: Float, x2: Float, y2: Float, maxSwipes: Int
    ): Boolean = swipeToEdge(x1, y1, x2, y2, maxSwipes, displayId)

    override suspend fun type(text: String, clear: Boolean) {
        NotificationUtils.update(ctx, title = ctx.getString(R.string.notification_type, text))
        type(text, displayId, clear)
    }

    override suspend fun key(keyCodes: IntArray) {
        key(keyCodes, keyCodes.joinToString("+"))
    }

    override suspend fun key(keyCodes: IntArray, rawKeys: String) {
        if (usesVirtualDisplay) validateVirtualDisplayKeys(keyCodes)
        NotificationUtils.update(ctx, title = ctx.getString(R.string.notification_key, rawKeys))
        sendKeyCodes(ctx, keyCodes, displayId)
    }

    override suspend fun launch(app: String) = launch(app, displayId) { appName ->
        NotificationUtils.update(ctx, title = ctx.getString(R.string.notification_launch, appName))
    }

    override suspend fun forceStop(app: String): Unit = forceStop(app) { appName ->
        NotificationUtils.update(
            ctx, title = ctx.getString(R.string.notification_force_stop, appName)
        )
    }

    override suspend fun openUrl(url: String) {
        NotificationUtils.update(ctx, title = ctx.getString(R.string.notification_open_url, url))
        openUrl(url, displayId)
    }

    override suspend fun getClipboard(): String = getClipboard(ctx)
    override suspend fun setClipboard(text: String) {
        NotificationUtils.update(
            ctx, title = ctx.getString(R.string.notification_set_clipboard, text)
        )
        setClipboard(ctx, text)
    }

    override suspend fun wait(seconds: Float, untilText: String?): Boolean {
        val waitLabel = untilText ?: "${formatWaitSeconds(seconds)}s"
        NotificationUtils.update(ctx, title = ctx.getString(R.string.notification_wait, waitLabel))
        return wait(seconds, untilText, displayId)
    }

    override suspend fun observe(spec: ObservationSpec): ObservationResult {
        val captured = captureScreenObservation(
            usesVirtualDisplay = usesVirtualDisplay,
            uiMode = spec.uiMode,
            returnScreenshot = spec.returnScreenshot,
            ruler = spec.ruler
        )
        return ObservationResult(uiText = captured.uiText, screenshot = captured.image)
    }
}

class UiActionSession(
    private val driver: UiActionDriver,
    private val delayFn: suspend (Long) -> Unit = { delay(it.milliseconds) },
    private val shortDelayMs: Long = SHORT_DELAY_TIME_MILLISECOND.toLong(),
    private val settleDelayMs: Long = MIN_DELAY_TIME_MILLISECOND.toLong()
) {
    private val actionMutex = Mutex()
    private var hasActed = false
    private var lastAction = ""
    private var settledAfterAction = false
    private var observeCalled = false

    private val capturedScreenshots = mutableListOf<InlineImageItem>()
    private val executedActions = mutableListOf<String>()
    private val consoleLogs = mutableListOf<String>()
    private val observeLogs = mutableListOf<ObserveLog>()
    private var returnValue: String? = null

    private data class ObserveLog(val note: String, val uiText: String, val hasImage: Boolean)

    fun appendLog(msg: String) {
        if (msg.isNotEmpty()) consoleLogs += msg
    }

    fun setReturnValue(value: String?) {
        if (value != null) returnValue = value.ifEmpty { "\"\"" }
    }

    private suspend fun <T> readLocked(block: suspend () -> T): T = actionMutex.withLock {
        currentCoroutineContext().ensureActive()
        block()
    }

    private suspend fun <T> runAction(name: String, block: suspend () -> T): T =
        actionMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (hasActed && lastAction != "wait" && name != "wait") {
                delayFn(shortDelayMs)
            }
            if (name != "wait") {
                driver.waitForPageStable()
            }
            block().also {
                hasActed = true
                lastAction = name
                settledAfterAction = false
            }
        }

    private fun parseFindArgs(fn: String, args: Array<Any?>): Pair<String, Boolean> {
        val query = args.requireNonBlankString(fn, 0, "text")
        val exact = args.getOrNull(1).optBoolean(fn, "exact", false)
        return query to exact
    }

    suspend fun getIdByText(args: Array<Any?>): Int? {
        val (query, exact) = parseFindArgs("getIdByText", args)
        return readLocked {
            if (hasActed && lastAction != "wait" && !settledAfterAction) {
                delayFn(shortDelayMs)
                settledAfterAction = true
            }
            driver.findNodeId(query, exact)
        }
    }

    suspend fun getIdsByText(args: Array<Any?>): List<Int> {
        val (query, exact) = parseFindArgs("getIdsByText", args)
        return readLocked {
            if (hasActed && lastAction != "wait" && !settledAfterAction) {
                delayFn(shortDelayMs)
                settledAfterAction = true
            }
            driver.findNodeIds(query, exact)
        }
    }

    suspend fun tapNode(args: Array<Any?>) {
        val id = args.requireInt("tapNode", 0, "id")
        val opts = parseTapOpts("tapNode", args.getOrNull(1), allowExpect = true)
        runAction("tapNode") {
            val target = driver.resolveNodeTarget(id, refresh = true)
            if (opts.expect != null && target.text != opts.expect) {
                uiError(
                    "tapNode",
                    "Node #$id text mismatch: expected \"${opts.expect}\", got \"${target.text}\""
                )
            }
            driver.onTap(target.text)
            executeTap(target.nx.toFloat(), target.ny.toFloat(), target.label, opts)
        }
    }

    suspend fun tap(args: Array<Any?>) {
        val (x, y) = args.requireVec2("tap", 0, "pos")
        val opts = parseTapOpts("tap", args.getOrNull(1))
        driver.onTap()
        runAction("tap") { executeTap(x, y, "", opts) }
    }

    private suspend fun executeTap(x: Float, y: Float, label: String, opts: TapOpts) {
        val target = if (label.isNotEmpty()) label else "[${x.toInt()}, ${y.toInt()}]"
        when {
            opts.holdSec != null -> {
                driver.longPress(x, y, opts.holdSec)
                executedActions += "longPress($target, ${opts.holdSec}s)"
            }

            opts.count == 1 -> {
                driver.tap(x, y)
                executedActions += "tap($target)"
            }

            else -> {
                repeat(opts.count) { i ->
                    driver.tap(x, y)
                    if (i < opts.count - 1) delayFn(nextLong(95, 105))
                }
                executedActions += "tap($target, x${opts.count})"
            }
        }
    }

    suspend fun swipe(args: Array<Any?>) {
        val (x1, y1) = args.requireVec2("swipe", 0, "from")
        val (x2, y2) = args.requireVec2("swipe", 1, "to")
        val overrideDurationMs = parseSwipeDuration(args.getOrNull(2))
        runAction("swipe") {
            driver.swipe(x1, y1, x2, y2, overrideDurationMs)
            executedActions += "swipe([${x1.toInt()},${y1.toInt()}] -> [${x2.toInt()},${y2.toInt()}])"
        }
    }

    suspend fun swipeUntil(args: Array<Any?>): Boolean {
        val (x1, y1) = args.requireVec2("swipeUntil", 0, "from")
        val (x2, y2) = args.requireVec2("swipeUntil", 1, "to")
        val keyword = args.requireNonBlankString("swipeUntil", 2, "text")
        val maxSwipes = args.getOrNull(3)?.asIntStrict("swipeUntil", "maxSwipes") ?: 10
        if (maxSwipes < 1) uiError(
            "swipeUntil", "'maxSwipes' must be >= 1", errorType = "RangeError"
        )
        return runAction("swipeUntil") {
            val found = driver.swipeUntil(x1, y1, x2, y2, keyword, maxSwipes)
            executedActions += "swipeUntil(\"${keyword.preview()}\") -> $found"
            found
        }
    }

    suspend fun swipeToEdge(args: Array<Any?>): Boolean {
        val (x1, y1) = args.requireVec2("swipeToEdge", 0, "from")
        val (x2, y2) = args.requireVec2("swipeToEdge", 1, "to")
        val maxSwipes = args.getOrNull(2)?.asIntStrict("swipeToEdge", "maxSwipes") ?: 20
        if (maxSwipes < 1) uiError(
            "swipeToEdge", "'maxSwipes' must be >= 1", errorType = "RangeError"
        )
        return runAction("swipeToEdge") {
            val reached = driver.swipeToEdge(x1, y1, x2, y2, maxSwipes)
            executedActions += "swipeToEdge([${x1.toInt()},${y1.toInt()}] -> [${x2.toInt()},${y2.toInt()}]) -> $reached"
            reached
        }
    }

    suspend fun type(args: Array<Any?>) {
        val text = args.requireString("type", 0, "text")
        val clear = args.getOrNull(1).optBoolean("type", "clear", true)
        runAction("type") {
            driver.type(text, clear = clear)
            executedActions += "type(\"${text.preview()}\")"
        }
    }

    suspend fun key(args: Array<Any?>) {
        val keyCodes = parseKeyCodes(args)
        val rawKeys = formatRawKeys(args)
        runAction("key") {
            driver.key(keyCodes, rawKeys)
            executedActions += "key($rawKeys)"
        }
    }

    suspend fun launch(args: Array<Any?>) {
        val app = args.requireNonBlankString("launch", 0, "app")
        runAction("launch") {
            driver.launch(app)
            executedActions += "launch(\"$app\")"
        }
    }

    suspend fun forceStop(args: Array<Any?>) {
        val app = args.requireNonBlankString("forceStop", 0, "app")
        runAction("forceStop") {
            driver.forceStop(app)
            executedActions += "forceStop(\"$app\")"
        }
    }

    suspend fun openUrl(args: Array<Any?>) {
        val url = args.requireNonBlankString("openUrl", 0, "url")
        runAction("openUrl") {
            driver.openUrl(url)
            executedActions += "openUrl(\"${url.preview()}\")"
        }
    }

    suspend fun getClipboard(): String = readLocked {
        if (hasActed && lastAction != "wait") delayFn(shortDelayMs)
        driver.getClipboard()
    }

    suspend fun setClipboard(args: Array<Any?>) {
        val text = args.requireString("setClipboard", 0, "text")
        readLocked {
            driver.setClipboard(text)
            executedActions += "setClipboard(\"${text.preview()}\")"
        }
    }

    suspend fun wait(args: Array<Any?>): Boolean {
        val seconds = args.requireFloat("wait", 0, "seconds")
        if (seconds < 0f) uiError("wait", "'seconds' must be >= 0", errorType = "RangeError")
        val untilText = args.getOrNull(1)?.let {
            (it as? String) ?: throw typeError("wait", "untilText", "a string", it)
        }?.takeIf { it.isNotEmpty() }
        return runAction("wait") {
            val ok = driver.wait(seconds, untilText)
            executedActions += if (untilText != null) "wait(${seconds}s, \"${untilText.preview()}\") -> $ok" else "wait(${seconds}s)"
            ok
        }
    }

    private suspend fun performObserveLocked(spec: ObservationSpec): ObservationResult {
        observeCalled = true
        val obs = driver.observe(spec)
        hasActed = false
        lastAction = "observe"
        settledAfterAction = false
        if (obs.screenshot != null) capturedScreenshots += obs.screenshot
        val note = formatObservationToolNote(obs.uiText, obs.screenshot != null)
        if (note.isNotEmpty()) {
            consoleLogs += note
            observeLogs += ObserveLog(note, obs.uiText, obs.screenshot != null)
        }
        return obs
    }

    suspend fun finishNormally(): JsExecutionOutcome = readLocked {
        if (hasActed && lastAction != "wait") delayFn(settleDelayMs)
        if (observeCalled && hasActed) performObserveLocked(ObservationSpec())
        JsExecutionOutcome(
            observeCalled = observeCalled,
            screenshots = capturedScreenshots.toList(),
            actions = executedActions.toList(),
            logs = logsForModel(),
            returnValue = returnValue,
            error = null
        )
    }

    private fun logsForModel(): List<String> {
        val rv = returnValue
        if (rv == null || observeLogs.isEmpty()) return consoleLogs.toList()
        val dedup = observeLogs.filter { it.uiText == rv }
        if (dedup.isEmpty()) return consoleLogs.toList()
        val dedupByNote = dedup.associateBy { it.note }
        return consoleLogs.mapNotNull { entry ->
            val d = dedupByNote[entry] ?: return@mapNotNull entry
            if (d.hasImage) SCREENSHOT_REDIRECTED_NOTE else null
        }
    }

    suspend fun finishOnError(errorMessage: String): JsExecutionOutcome = readLocked {
        JsExecutionOutcome(
            observeCalled = observeCalled && !hasActed,
            screenshots = capturedScreenshots.toList(),
            actions = executedActions.toList(),
            logs = consoleLogs.toList(),
            returnValue = null,
            error = errorMessage
        )
    }

    suspend fun observe(args: Array<Any?>): String {
        val spec = parseObserveOpts(args.getOrNull(0), ObservationSpec())
        return readLocked {
            if (hasActed && lastAction != "wait") delayFn(settleDelayMs)
            performObserveLocked(spec).uiText
        }
    }
}

private class RuntimeHolder(val quickJs: QuickJs) {
    @Volatile
    var currentSession: UiActionSession? = null

    fun requireSession(): UiActionSession = currentSession
        ?: throw IllegalStateException("ReferenceError: UI runtime session is not active")
}

internal fun uiError(
    fn: String, reason: String, hint: String? = null, errorType: String = "Error"
): Nothing {
    val msg = if (hint != null) "$reason. $hint" else reason
    throw IllegalArgumentException("$errorType: $fn(): $msg")
}

object UiJsExecutor {
    private const val JS_MEMORY_LIMIT_BYTES = 64L * 1024 * 1024
    private const val BOOTSTRAP_FILENAME = "__bootstrap__.js"
    private const val SCRIPT_FILENAME = "main.js"
    private val execMutex = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var runtimeHolder: RuntimeHolder? = null

    private const val BOOTSTRAP_JS = """
        (() => {
          const fmt = (v) => {
            if (v === undefined) return "undefined";
            if (v === null) return "null";
            if (typeof v === "string") return v;
            if (typeof v === "number" || typeof v === "boolean" || typeof v === "bigint") return String(v);
            if (v instanceof Error) return v.stack || (v.name + ": " + v.message);
            if (typeof v === "function") return "[Function" + (v.name ? ": " + v.name : "") + "]";
            try { return JSON.stringify(v); } catch (_) { return String(v); }
          };
          const log = (p) => (...a) => __ui_log((p || "") + a.map(fmt).join(" "));
          globalThis.console = { log: log(), info: log(), debug: log(), warn: log("[warn] "), error: log("[error] ") };
          globalThis.print = log();
          Object.defineProperty(globalThis, "__ui_fmt", { value: fmt });

          const ctors = { Error, TypeError, RangeError, ReferenceError, SyntaxError };
          const stripBootstrap = (stack) => typeof stack === "string"
            ? stack.split("\n").filter((l) => l.trim() && !l.includes("__bootstrap__.js")).join("\n")
            : "";
          const wrapErr = (err, siteStack) => {
            let clean = err && typeof err === "object" && "message" in err
              ? String(err.message)
              : String(err);
            while (/^Error:\s*(?=[A-Za-z]*Error:\s*)/.test(clean)) {
              clean = clean.replace(/^Error:\s*/, "");
            }
            const m = /^([A-Za-z]*Error):\s*([\s\S]*)$/.exec(clean);
            const name = m ? m[1] : (err && typeof err === "object" && typeof err.name === "string" ? err.name : "Error");
            const msg = m ? m[2] : clean;
            const Ctor = ctors[name] || Error;
            const wrapped = new Ctor(msg);
            if (!(name in ctors)) wrapped.name = name;
            if (siteStack) wrapped.stack = siteStack;
            return wrapped;
          };
          const rawUi = globalThis.ui;
          if (rawUi && typeof rawUi === "object") {
            globalThis.ui = new Proxy(rawUi, {
              get(target, prop) {
                const fn = Reflect.get(target, prop, target);
                if (typeof fn !== "function") return fn;
                return function (...args) {
                  const siteStack = stripBootstrap(new Error().stack);
                  try {
                    const res = fn.apply(target, args);
                    if (res && typeof res.then === "function") {
                      return res.catch((err) => {
                        throw wrapErr(err, siteStack);
                      });
                    }
                    return res;
                  } catch (err) {
                    throw wrapErr(err, siteStack);
                  }
                };
              }
            });
          }
        })();
    """

    private suspend fun ensureRuntimeLocked(dispatcher: CoroutineDispatcher): RuntimeHolder {
        runtimeHolder?.takeIf { !it.quickJs.isClosed }?.let { return it }
        closeRuntimeLocked()

        val qjs = QuickJs.create(dispatcher)
        val holder = RuntimeHolder(qjs)
        try {
            qjs.memoryLimit = JS_MEMORY_LIMIT_BYTES
            qjs.define("ui") {
                asyncFunction("getIdByText") { holder.requireSession().getIdByText(it) }
                asyncFunction("getIdsByText") { holder.requireSession().getIdsByText(it) }
                asyncFunction("tapNode") { holder.requireSession().tapNode(it) }
                asyncFunction("tap") { holder.requireSession().tap(it) }
                asyncFunction("swipe") { holder.requireSession().swipe(it) }
                asyncFunction("swipeUntil") { holder.requireSession().swipeUntil(it) }
                asyncFunction("swipeToEdge") { holder.requireSession().swipeToEdge(it) }
                asyncFunction("type") { holder.requireSession().type(it) }
                asyncFunction("key") { holder.requireSession().key(it) }
                asyncFunction("launch") { holder.requireSession().launch(it) }
                asyncFunction("forceStop") { holder.requireSession().forceStop(it) }
                asyncFunction("openUrl") { holder.requireSession().openUrl(it) }
                asyncFunction("getClipboard") { _ -> holder.requireSession().getClipboard() }
                asyncFunction("setClipboard") { holder.requireSession().setClipboard(it) }
                asyncFunction("wait") { holder.requireSession().wait(it) }
                asyncFunction("observe") { holder.requireSession().observe(it) }
            }
            qjs.function("__ui_log") { args ->
                holder.currentSession?.appendLog(args.getOrNull(0)?.toString().orEmpty())
            }
            qjs.function("__ui_return") { args ->
                holder.currentSession?.setReturnValue(args.getOrNull(0)?.toString())
            }
            qjs.evaluate<Any?>(BOOTSTRAP_JS, filename = BOOTSTRAP_FILENAME)
            runtimeHolder = holder
            return holder
        } catch (t: Throwable) {
            runCatching { qjs.close() }
            throw t
        }
    }

    private fun closeRuntimeLocked() {
        val holder = runtimeHolder ?: return
        runtimeHolder = null
        holder.currentSession = null
        runCatching { if (!holder.quickJs.isClosed) holder.quickJs.close() }
    }

    suspend fun reset() = execMutex.withLock { closeRuntimeLocked() }
    fun resetAsync() {
        cleanupScope.launch { reset() }
    }

    suspend fun execute(
        code: String, driver: UiActionDriver, dispatcher: CoroutineDispatcher = Dispatchers.IO
    ): JsExecutionOutcome = execMutex.withLock {
        val holder = ensureRuntimeLocked(dispatcher)
        val session = UiActionSession(driver = driver)
        val prepared = prepareUiJsCode(code)

        // 计算用户代码前的包装行数，用于还原报错行号
        val headerLineCount = 2 + prepared.hoistedFunctions.size
        val userLineCount = prepared.body.lines().size
        val wrappedCode = buildString {
            append("(async () => {\n  const __r = await (async () => {\n")
            for (fnName in prepared.hoistedFunctions) {
                append("    globalThis.").append(fnName).append(" = ").append(fnName).append(";\n")
            }
            append(prepared.body)
            append("\n  })();\n  if (__r !== undefined) __ui_return(__ui_fmt(__r));\n})();")
        }

        holder.currentSession = session
        try {
            holder.quickJs.evaluate<Any?>(wrappedCode, filename = SCRIPT_FILENAME)
            session.finishNormally()
        } catch (e: CancellationException) {
            closeRuntimeLocked()
            throw e
        } catch (e: QuickJsInterruptedException) {
            closeRuntimeLocked()
            throw e
        } catch (t: Throwable) {
            if (t.message?.contains("out of memory", ignoreCase = true) == true) {
                closeRuntimeLocked()
            }
            val cleanError = formatJsExecutionError(t, headerLineCount, userLineCount)
            session.finishOnError(cleanError)
        } finally {
            holder.currentSession = null
        }
    }

    private val SCRIPT_FRAME_REGEX = Regex("""(?:main\.js|<eval>):(\d+)(?::(\d+))?""")

    private val REDUNDANT_ERROR_PREFIX_REGEX = Regex("""^(?:Error:\s+)+(?=[A-Za-z]*Error:\s*)""")

    private val ERROR_PREFIX_REGEX = Regex("""^[A-Za-z]*Error:\s*""")

    internal fun formatJsExecutionError(
        t: Throwable, headerLineCount: Int, userLineCount: Int = Int.MAX_VALUE
    ): String {
        val raw = t.message?.trim().orEmpty().ifEmpty { t::class.simpleName ?: "Unknown error" }
        val lines = raw.lines()

        var headline = REDUNDANT_ERROR_PREFIX_REGEX.replaceFirst(lines.first().trim(), "").trim()
        if (headline.isEmpty()) {
            headline = t::class.simpleName ?: "Error"
        }
        if (!ERROR_PREFIX_REGEX.containsMatchIn(headline)) {
            headline = "Error: $headline"
        }

        fun extractUserLocation(frame: String): String? {
            val match = SCRIPT_FRAME_REGEX.find(frame) ?: return null
            val rawLine = match.groupValues[1].toIntOrNull() ?: return null
            val realLine = rawLine - headerLineCount
            return when {
                realLine in 1..userLineCount -> {
                    val col = match.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }
                    if (col != null) "line $realLine:$col" else "line $realLine"
                }

                realLine > userLineCount && userLineCount >= 1 -> "line $userLineCount"
                else -> null
            }
        }

        val stackLines = buildList {
            addAll(lines.drop(1))
            if (t is QuickJsException && !t.stack.isNullOrBlank()) {
                addAll(t.stack.orEmpty().lines())
            }
        }

        val userLocation = stackLines.firstNotNullOfOrNull(::extractUserLocation)
            ?: (t as? QuickJsException)?.takeIf {
                it.fileName == SCRIPT_FILENAME || it.fileName == "<eval>"
            }?.lineNumber?.let { rawLine ->
                val realLine = rawLine - headerLineCount
                when {
                    realLine in 1..userLineCount -> {
                        val col = t.columnNumber
                        if (col != null) "line $realLine:$col" else "line $realLine"
                    }

                    realLine > userLineCount && userLineCount >= 1 -> "line $userLineCount"
                    else -> null
                }
            } ?: extractUserLocation(lines.first())

        return if (userLocation != null) "$headline (at $userLocation)" else headline
    }
}

internal data class PreparedJsCode(
    val body: String, val hoistedFunctions: List<String>
)

internal fun prepareUiJsCode(code: String): PreparedJsCode = JsTopLevelRewriter(code).rewrite()

private class JsTopLevelRewriter(private val src: String) {
    private val n = src.length
    private val out = StringBuilder(n + 64)
    private val hoistedFunctions = LinkedHashSet<String>()
    private var pos = 0

    private var braceDepth = 0
    private var parenDepth = 0
    private var bracketDepth = 0
    private val templateBraces = ArrayDeque<Int>()

    private var atStmtStart = true
    private var prevTok: String? = null
    private var regexAllowed = true

    // Single-pass state for top-level `var` / `let` / `const` declarations
    private var inVarDecl = false
    private var varIdent: String? = null
    private var varHasInit = false
    private var varDestructuring = false

    private fun isDepthZero() =
        braceDepth == 0 && parenDepth == 0 && bracketDepth == 0 && templateBraces.isEmpty()

    private fun flushVarItem(terminator: String) {
        if (varDestructuring) {
            out.append(')')
        } else if (varIdent != null && !varHasInit) {
            out.append("globalThis.").append(varIdent).append(" = undefined")
        }
        out.append(terminator)
        varIdent = null
        varHasInit = false
        varDestructuring = false
    }

    fun rewrite(): PreparedJsCode {
        while (pos < n) {
            val ch = src[pos]
            when {
                ch == ' ' || ch == '\t' || ch == '\u000B' || ch == '\u000C' || ch == '\uFEFF' -> {
                    out.append(ch); pos++
                }

                ch == '\r' || ch == '\n' -> {
                    val nlStart = pos++
                    if (ch == '\r' && pos < n && src[pos] == '\n') pos++
                    val nl = src.substring(nlStart, pos)
                    if (isDepthZero() && prevTok !in CONTINUATION_PREV && !nextContinuesExpr(pos)) {
                        if (inVarDecl) {
                            flushVarItem(";")
                            inVarDecl = false
                        }
                        out.append(nl)
                        atStmtStart = true
                    } else {
                        out.append(nl)
                    }
                }

                ch == '/' && pos + 1 < n && src[pos + 1] == '/' -> emitLineComment()

                ch == '/' && pos + 1 < n && src[pos + 1] == '*' -> {
                    val hadNl = emitBlockComment()
                    if (hadNl && isDepthZero() && prevTok !in CONTINUATION_PREV && !nextContinuesExpr(
                            pos
                        )
                    ) {
                        if (inVarDecl) {
                            flushVarItem(";")
                            inVarDecl = false
                        }
                        atStmtStart = true
                    }
                }

                ch == '\'' || ch == '"' -> {
                    emitString(ch)
                    markValue("string")
                }

                ch == '`' -> {
                    out.append(ch); pos++
                    scanTemplate()
                    markValue("template")
                }

                ch == '/' && regexAllowed -> {
                    emitRegex()
                    markValue("regex")
                }

                ch == '{' -> {
                    if (inVarDecl && isDepthZero() && varIdent == null && !varHasInit) {
                        out.append('(')
                        varDestructuring = true
                        varHasInit = true
                    }
                    out.append(ch); pos++; braceDepth++
                    atStmtStart = false; prevTok = "{"; regexAllowed = true
                }

                ch == '}' -> {
                    out.append(ch); pos++
                    if (templateBraces.lastOrNull() == braceDepth) {
                        braceDepth--; templateBraces.removeLast()
                        scanTemplate()
                        markValue("template")
                    } else {
                        if (braceDepth > 0) braceDepth--
                        if (isDepthZero() && !inVarDecl) atStmtStart = true
                        prevTok = "}"; regexAllowed = true
                    }
                }

                ch == '(' -> {
                    out.append(ch); pos++; parenDepth++
                    atStmtStart = false; prevTok = "("; regexAllowed = true
                }

                ch == ')' -> {
                    out.append(ch); pos++
                    if (parenDepth > 0) parenDepth--
                    markValue(")")
                }

                ch == '[' -> {
                    if (inVarDecl && isDepthZero() && varIdent == null && !varHasInit) {
                        out.append('(')
                        varDestructuring = true
                        varHasInit = true
                    }
                    out.append(ch); pos++; bracketDepth++
                    atStmtStart = false; prevTok = "["; regexAllowed = true
                }

                ch == ']' -> {
                    out.append(ch); pos++
                    if (bracketDepth > 0) bracketDepth--
                    markValue("]")
                }

                ch == ';' -> {
                    pos++
                    if (inVarDecl && isDepthZero()) {
                        flushVarItem(";")
                        inVarDecl = false
                    } else {
                        out.append(';')
                    }
                    if (isDepthZero()) atStmtStart = true
                    prevTok = ";"; regexAllowed = true
                }

                ch == ',' && inVarDecl && isDepthZero() -> {
                    pos++
                    flushVarItem("; ")
                    atStmtStart = false; prevTok = ","; regexAllowed = true
                }

                ch == '=' && inVarDecl && isDepthZero() && !varHasInit && src.getOrNull(pos + 1) != '=' && src.getOrNull(
                    pos + 1
                ) != '>' -> {
                    pos++
                    varIdent?.let { out.append("globalThis.").append(it) }
                    out.append(" =")
                    varHasInit = true
                    atStmtStart = false; prevTok = "="; regexAllowed = true
                }

                isIdentStart(ch) -> {
                    val identStart = pos
                    val ident = readIdent()
                    if (inVarDecl && isDepthZero() && varIdent == null && !varHasInit) {
                        varIdent = ident
                        atStmtStart = false; prevTok = ident; regexAllowed = false
                        continue
                    }
                    if (isDepthZero() && atStmtStart && prevTok != ".") {
                        when {
                            (ident == "var" || ident == "let" || ident == "const") && hasVarBindingNext() -> {
                                skipInlineWs()
                                inVarDecl = true
                                varIdent = null; varHasInit = false; varDestructuring = false
                                continue
                            }

                            ident == "function" -> {
                                emitFunctionDecl(); continue
                            }

                            ident == "async" && peekKeyword("function") -> {
                                out.append(src, identStart, pos)
                                copyWsAndComments()
                                readIdent()
                                emitFunctionDecl(); continue
                            }

                            ident == "class" && peekNextIdent() != null -> {
                                val cls = peekNextIdent()!!
                                out.append("globalThis.").append(cls).append(" = ").append(ident)
                                copyWsAndComments()
                                out.append(readIdent())
                                markValue("class"); continue
                            }
                        }
                    }
                    out.append(ident)
                    atStmtStart = false; prevTok = ident; regexAllowed = ident in REGEX_PRE_KEYWORDS
                }

                ch.isDigit() -> {
                    val start = pos
                    while (pos < n) {
                        val c = src[pos]
                        if (c.isLetterOrDigit() || c == '.' || c == '_' || ((c == '+' || c == '-') && (src[pos - 1] == 'e' || src[pos - 1] == 'E'))) pos++ else break
                    }
                    out.append(src, start, pos)
                    markValue("number")
                }

                else -> {
                    val op = readOp()
                    out.append(op)
                    atStmtStart = false; prevTok = op; regexAllowed = op !in NON_REGEX_PRE_OPS
                }
            }
        }
        if (inVarDecl) flushVarItem(";")
        return PreparedJsCode(out.toString(), hoistedFunctions.toList())
    }

    private fun markValue(tok: String) {
        atStmtStart = false; prevTok = tok; regexAllowed = false
    }

    private fun emitFunctionDecl() {
        out.append("function")
        copyWsAndComments()
        if (pos < n && src[pos] == '*') {
            out.append('*'); pos++; copyWsAndComments()
        }
        if (pos < n && isIdentStart(src[pos])) {
            val name = readIdent()
            hoistedFunctions += name
            out.append(name)
        }
        atStmtStart = false; prevTok = "function"; regexAllowed = true
    }

    private fun scanTemplate() {
        while (pos < n) {
            val ch = src[pos]
            when {
                ch == '\\' -> {
                    out.append(ch); pos++
                    if (pos < n) {
                        out.append(src[pos]); pos++
                    }
                }

                ch == '`' -> {
                    out.append(ch); pos++; return
                }

                ch == '$' && pos + 1 < n && src[pos + 1] == '{' -> {
                    out.append("\${"); pos += 2
                    braceDepth++; templateBraces.addLast(braceDepth)
                    return
                }

                else -> {
                    out.append(ch); pos++
                }
            }
        }
    }

    private fun hasVarBindingNext(): Boolean {
        var i = pos
        while (i < n && (src[i] == ' ' || src[i] == '\t')) i++
        return i < n && (src[i] == '{' || src[i] == '[' || isIdentStart(src[i]))
    }

    private fun skipInlineWs() {
        while (pos < n && (src[pos] == ' ' || src[pos] == '\t')) pos++
    }

    private fun peekKeyword(kw: String): Boolean {
        var i = pos
        while (i < n && (src[i] == ' ' || src[i] == '\t')) i++
        if (i == pos || !src.startsWith(kw, i)) return false
        val end = i + kw.length
        return end >= n || !isIdentPart(src[end])
    }

    private fun peekNextIdent(): String? {
        var i = pos
        while (i < n && src[i].isWhitespace()) i++
        if (i == pos || i >= n || !isIdentStart(src[i])) return null
        val start = i
        while (i < n && isIdentPart(src[i])) i++
        return src.substring(start, i)
    }

    private fun copyWsAndComments() {
        while (pos < n) {
            when {
                src[pos].isWhitespace() -> {
                    out.append(src[pos]); pos++
                }

                src[pos] == '/' && src.getOrNull(pos + 1) == '/' -> emitLineComment()
                src[pos] == '/' && src.getOrNull(pos + 1) == '*' -> emitBlockComment()
                else -> return
            }
        }
    }

    private fun emitLineComment() {
        val s = pos; pos += 2
        while (pos < n && src[pos] != '\n' && src[pos] != '\r') pos++
        out.append(src, s, pos)
    }

    private fun emitBlockComment(): Boolean {
        val s = pos;
        var nl = false; pos += 2
        while (pos < n) {
            if (src[pos] == '\n' || src[pos] == '\r') nl = true
            if (src[pos] == '*' && src.getOrNull(pos + 1) == '/') {
                pos += 2; break
            }
            pos++
        }
        out.append(src, s, pos)
        return nl
    }

    private fun emitString(quote: Char) {
        val s = pos++
        while (pos < n) {
            val c = src[pos++]
            if (c == '\\' && pos < n) pos++ else if (c == quote) break
        }
        out.append(src, s, pos)
    }

    private fun emitRegex() {
        val s = pos++;
        var inClass = false
        while (pos < n) {
            when (val c = src[pos++]) {
                '\\' -> if (pos < n) pos++
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) {
                    while (pos < n && src[pos].isLetter()) pos++; break
                }

                '\n', '\r' -> break
            }
        }
        out.append(src, s, pos)
    }

    private fun readIdent(): String {
        val s = pos++
        while (pos < n && isIdentPart(src[pos])) pos++
        return src.substring(s, pos)
    }

    private fun readOp(): String {
        val s = pos
        val c = src[pos++]
        val next = src.getOrNull(pos)
        if (next != null) {
            when {
                c == '=' && next == '>' -> pos++
                (c == '+' || c == '-' || c == '&' || c == '|' || c == '?' || c == '*') && next == c -> pos++
                c == '?' && next == '.' -> pos++
                (c in "=!<>" || c in "+-*/%&|^") && next == '=' -> {
                    pos++
                    if ((c == '=' || c == '!') && src.getOrNull(pos) == '=') pos++
                }
            }
        }
        return src.substring(s, pos)
    }

    private fun nextContinuesExpr(from: Int): Boolean {
        var i = from
        while (i < n) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && src.getOrNull(i + 1) == '/' -> {
                    i += 2; while (i < n && src[i] != '\n' && src[i] != '\r') i++
                }

                c == '/' && src.getOrNull(i + 1) == '*' -> {
                    i += 2; while (i + 1 < n && !(src[i] == '*' && src[i + 1] == '/')) i++; i += 2
                }

                else -> return c in ".?:,=*/%&|^<>"
            }
        }
        return false
    }

    private fun isIdentStart(c: Char) = c == '_' || c == '$' || c.isLetter()
    private fun isIdentPart(c: Char) = c == '_' || c == '$' || c.isLetterOrDigit()

    companion object {
        private val REGEX_PRE_KEYWORDS = setOf(
            "return",
            "throw",
            "await",
            "typeof",
            "void",
            "delete",
            "in",
            "of",
            "case",
            "new",
            "else",
            "do"
        )
        private val NON_REGEX_PRE_OPS = setOf("++", "--", ".", ")")
        private val CONTINUATION_PREV = setOf(
            "=",
            "+=",
            "-=",
            "*=",
            "/=",
            "%=",
            "&=",
            "|=",
            "^=",
            "=>",
            ",",
            ".",
            "?.",
            "+",
            "-",
            "*",
            "/",
            "%",
            "**",
            "&&",
            "||",
            "??",
            "&",
            "|",
            "^",
            "?",
            ":",
            "==",
            "===",
            "!=",
            "!==",
            "<",
            "<=",
            ">",
            ">=",
            "!",
            "~",
            "(",
            "[",
            "{",
            "return",
            "throw",
            "await",
            "typeof",
            "void",
            "delete",
            "in",
            "of",
            "instanceof",
            "new",
            "else",
            "do",
            "case"
        )
    }
}

private data class TapOpts(
    val count: Int = 1, val holdSec: Float? = null, val expect: String? = null
)

private fun parseTapOpts(fn: String, arg: Any?, allowExpect: Boolean = false): TapOpts {
    val map = arg.optOptions(fn, "opts")
    val count = map["count"]?.asIntStrict(fn, "opts.count") ?: 1
    if (count < 1) throw IllegalArgumentException("RangeError: $fn(): 'opts.count' must be >= 1")
    val holdSec = map["holdSec"]?.asFloatFinite(fn, "opts.holdSec")
    if (holdSec != null) {
        if (holdSec <= 0f) throw IllegalArgumentException("RangeError: $fn(): 'opts.holdSec' must be > 0")
        if (map["count"] != null && count != 1) {
            throw IllegalArgumentException("TypeError: $fn(): 'opts.count' and 'opts.holdSec' cannot be used together")
        }
    }
    val rawExpect = map["expect"]
    val expect = if (rawExpect != null) {
        if (!allowExpect) {
            throw IllegalArgumentException("TypeError: $fn(): 'opts.expect' is not supported")
        }
        rawExpect as? String ?: throw typeError(fn, "opts.expect", "a string", rawExpect)
    } else null
    return TapOpts(count = count, holdSec = holdSec, expect = expect)
}

private fun parseSwipeDuration(arg: Any?): Long? {
    val raw = if (arg is Map<*, *>) arg["overrideDurationMs"] else arg
    if (raw == null) return null
    val ms = raw.asFloatFinite("swipe", "overrideDurationMs").toDouble().roundToLong()
    if (ms <= 0L) throw IllegalArgumentException("RangeError: swipe(): 'overrideDurationMs' must be > 0")
    return ms
}

internal const val SCREENSHOT_REDIRECTED_NOTE =
    "[The returned screenshot was redirected into the user message]"

internal fun formatObservationToolNote(uiText: String, hasImage: Boolean): String = buildString {
    if (uiText.isNotEmpty()) append(uiText)
    if (hasImage) {
        if (isNotEmpty()) append('\n')
        append(SCREENSHOT_REDIRECTED_NOTE)
    }
}

internal fun extractRawKeyTokens(args: Array<Any?>): List<Any?> {
    if (args.isEmpty()) {
        throw IllegalArgumentException("TypeError: key(): missing required argument 'keys'")
    }
    val tokens = if (args.size == 1) {
        when (val first = args[0]) {
            is List<*> -> first
            is Array<*> -> first.toList()
            else -> listOf(first)
        }
    } else {
        args.toList()
    }
    if (tokens.isEmpty()) {
        throw IllegalArgumentException("RangeError: key(): 'keys' must not be empty")
    }
    return tokens
}

internal fun formatRawKeys(args: Array<Any?>): String =
    extractRawKeyTokens(args).joinToString("+") { item ->
        when (item) {
            is String -> item.trim()
            is Number -> item.asIntStrict("key", "keycode").toString()
            else -> item.toString()
        }
    }

internal fun formatWaitSeconds(seconds: Float): String =
    if (seconds % 1f == 0f && seconds in 0f..1e9f) {
        seconds.toLong().toString()
    } else {
        seconds.toString()
    }

internal fun parseKeyCodes(args: Array<Any?>): IntArray {
    val tokens = extractRawKeyTokens(args)

    val result = ArrayList<Int>(tokens.size)
    for (item in tokens) {
        when (item) {
            is Number -> {
                val code = item.asIntStrict("key", "keycode")
                if (code <= 0) throw IllegalArgumentException("RangeError: key(): invalid keycode $code")
                result += code
            }

            is String -> {
                val trimmed = item.trim()
                if (trimmed.isEmpty()) {
                    throw IllegalArgumentException("RangeError: key(): key name must not be empty")
                }
                val parts =
                    if ('+' in trimmed && trimmed != "+") trimmed.split('+') else listOf(trimmed)
                for (part in parts) {
                    val code = resolveKeyCode(part)
                    if (code <= 0) throw IllegalArgumentException("Error: key(): unknown key '$part'")
                    result += code
                }
            }

            else -> throw typeError("key", "keys", "a key name, keycode, or array", item)
        }
    }
    return result.toIntArray()
}

internal val BLOCKED_KEYCODES_VIRTUAL_SCREEN = setOf(
    KeyEvent.KEYCODE_HOME,
    KeyEvent.KEYCODE_APP_SWITCH,
    KeyEvent.KEYCODE_NOTIFICATION,
    KeyEvent.KEYCODE_ALL_APPS,
    KeyEvent.KEYCODE_POWER,
    KeyEvent.KEYCODE_SLEEP,
    KeyEvent.KEYCODE_WAKEUP,
    KeyEvent.KEYCODE_MENU,
    KeyEvent.KEYCODE_CAMERA,
    KeyEvent.KEYCODE_RECENT_APPS,
    KeyEvent.KEYCODE_SETTINGS
)

private val ALT_META_KEYCODES = setOf(
    KeyEvent.KEYCODE_ALT_LEFT,
    KeyEvent.KEYCODE_ALT_RIGHT,
    KeyEvent.KEYCODE_META_LEFT,
    KeyEvent.KEYCODE_META_RIGHT
)

internal fun validateVirtualDisplayKeys(keyCodes: IntArray) {
    val blockedSingle = keyCodes.firstOrNull { it in BLOCKED_KEYCODES_VIRTUAL_SCREEN }
    if (blockedSingle != null) {
        val keyLabel =
            runCatching { KeyEvent.keyCodeToString(blockedSingle) }.getOrDefault("KEYCODE_$blockedSingle")
        throw IllegalArgumentException(
            "Error: key(): $keyLabel ($blockedSingle) is blocked in virtual screen"
        )
    }

    if (KeyEvent.KEYCODE_TAB in keyCodes && keyCodes.any { it in ALT_META_KEYCODES }) {
        throw IllegalArgumentException("Error: key(): Multitasking is blocked in virtual screen")
    }
}

internal fun resolveKeyCode(raw: String): Int {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return 0
    trimmed.toIntOrNull()?.let { return if (it > 0) it else 0 }

    val normalized = trimmed.lowercase().replace('-', '_')
    val noPrefix = normalized.removePrefix("keycode_")
    KEY_ALIASES[noPrefix]?.let { return it }

    if (noPrefix.length == 1) {
        val c = noPrefix[0]
        if (c in 'a'..'z') return KeyEvent.KEYCODE_A + (c - 'a')
        if (c in '0'..'9') return KeyEvent.KEYCODE_0 + (c - '0')
    }

    val keyName = "KEYCODE_${noPrefix.uppercase()}"
    return runCatching { KeyEvent.keyCodeFromString(keyName) }.getOrDefault(0)
}

private val KEY_ALIASES = mapOf(
    "return" to KeyEvent.KEYCODE_ENTER,
    "esc" to KeyEvent.KEYCODE_ESCAPE,
    "delete" to KeyEvent.KEYCODE_DEL,
    "backspace" to KeyEvent.KEYCODE_DEL,
    "up" to KeyEvent.KEYCODE_DPAD_UP,
    "down" to KeyEvent.KEYCODE_DPAD_DOWN,
    "left" to KeyEvent.KEYCODE_DPAD_LEFT,
    "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
    "center" to KeyEvent.KEYCODE_DPAD_CENTER,
    "ctrl" to KeyEvent.KEYCODE_CTRL_LEFT,
    "control" to KeyEvent.KEYCODE_CTRL_LEFT,
    "shift" to KeyEvent.KEYCODE_SHIFT_LEFT,
    "alt" to KeyEvent.KEYCODE_ALT_LEFT,
    "meta" to KeyEvent.KEYCODE_META_LEFT,
    "win" to KeyEvent.KEYCODE_META_LEFT,
    "cmd" to KeyEvent.KEYCODE_META_LEFT,
    "command" to KeyEvent.KEYCODE_META_LEFT,
    "super" to KeyEvent.KEYCODE_META_LEFT,
    "mute" to KeyEvent.KEYCODE_VOLUME_MUTE
)

private fun parseObserveOpts(arg: Any?, current: ObservationSpec): ObservationSpec {
    val map = arg.optOptions("observe", "opts")
    val uiMode = map["ui"]?.let {
        val uiStr = (it as? String)?.trim()?.lowercase() ?: throw typeError(
            "observe", "opts.ui", "a string", it
        )
        when (uiStr) {
            "auto" -> UIMode.AUTO
            "diff" -> UIMode.DIFF
            "full" -> UIMode.FULL
            "none" -> UIMode.NONE
            else -> throw IllegalArgumentException(
                "TypeError: observe(): 'opts.ui' must be one of \"auto\", \"diff\", \"full\", \"none\""
            )
        }
    } ?: current.uiMode
    return ObservationSpec(
        uiMode = uiMode, returnScreenshot = map["screenshot"].optBoolean(
            "observe", "opts.screenshot", current.returnScreenshot
        ), ruler = map["ruler"].optBoolean("observe", "opts.ruler", current.ruler)
    )
}

private fun jsTypeOf(v: Any?): String = when (v) {
    null -> "null"
    is Boolean -> "boolean"
    is Number -> "number"
    is String -> "string"
    is List<*>, is Array<*> -> "array"
    else -> "object"
}

private fun typeError(fn: String, param: String, expected: String, actual: Any?) =
    IllegalArgumentException("TypeError: $fn(): '$param' must be $expected, got ${jsTypeOf(actual)}")

private fun Array<Any?>.requireArg(fn: String, index: Int, param: String): Any? {
    if (index >= size) {
        throw IllegalArgumentException("TypeError: $fn(): missing required argument '$param'")
    }
    return this[index]
}

private fun Array<Any?>.requireString(fn: String, index: Int, param: String): String {
    val v = requireArg(fn, index, param)
    return v as? String ?: throw typeError(fn, param, "a string", v)
}

private fun Array<Any?>.requireNonBlankString(fn: String, index: Int, param: String): String =
    requireString(fn, index, param).takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("RangeError: $fn(): '$param' must be a non-empty string")

private fun Array<Any?>.requireInt(fn: String, index: Int, param: String): Int =
    requireArg(fn, index, param).asIntStrict(fn, param)

private fun Array<Any?>.requireFloat(fn: String, index: Int, param: String): Float =
    requireArg(fn, index, param).asFloatFinite(fn, param)

private fun Array<Any?>.requireVec2(fn: String, index: Int, param: String): Pair<Float, Float> {
    val v = requireArg(fn, index, param)
    val items = when (v) {
        is List<*> -> v
        is Array<*> -> v.toList()
        else -> throw typeError(fn, param, "a [x, y] array", v)
    }
    if (items.size != 2) {
        throw IllegalArgumentException("RangeError: $fn(): '$param' must be a [x, y] array of length 2")
    }
    return items[0].asFloatFinite(fn, "$param[0]") to items[1].asFloatFinite(fn, "$param[1]")
}

private fun Any?.optBoolean(fn: String, param: String, default: Boolean): Boolean =
    if (this == null) default else (this as? Boolean ?: throw typeError(
        fn, param, "a boolean", this
    ))

private fun Any?.optOptions(fn: String, param: String): Map<*, *> =
    if (this == null) emptyMap<Any?, Any?>() else (this as? Map<*, *> ?: throw typeError(
        fn, param, "an object", this
    ))

private fun Any?.asIntStrict(fn: String, param: String): Int = when (this) {
    is Int -> this
    is Long -> {
        if (this !in Int.MIN_VALUE..Int.MAX_VALUE) {
            throw IllegalArgumentException("RangeError: $fn(): '$param' is out of 32-bit integer range")
        }
        toInt()
    }

    is Number -> {
        val d = toDouble()
        if (!d.isFinite() || d % 1.0 != 0.0 || d !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
            throw typeError(fn, param, "an integer", this)
        }
        d.toInt()
    }

    else -> throw typeError(fn, param, "an integer", this)
}

private fun Any?.asFloatFinite(fn: String, param: String): Float {
    val d = (this as? Number)?.toDouble() ?: throw typeError(fn, param, "a number", this)
    if (!d.isFinite()) throw IllegalArgumentException("RangeError: $fn(): '$param' must be a finite number")
    return d.toFloat()
}

internal fun String.preview(maxLen: Int = 15): String =
    if (length <= maxLen) this else "${take(maxLen)}...($length chars)"