package com.xjyzs.operator.utils.execute

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Base64
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ImageMarker
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.ui.FloatingOverlay.Companion.HIDDEN_TRANSLATION_X
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds

const val MIN_DELAY_TIME_MILLISECOND = 1500 // 内置的通用最小等待时间
const val SHORT_DELAY_TIME_MILLISECOND = 500 // 内置的短等待时间

const val MESSAGE_USING_LAUNCH = "Use ui.launch() to launch apps"
private const val MIN_POLL_INTERVAL_MS = 250L
private const val MAX_POLL_INTERVAL_MS = 1200L
private const val UNREADABLE_RETRY_COUNT = 3
private const val UNREADABLE_RETRY_DELAY_MS = 200L
private const val WEBVIEW_CONTENT_MAX_WAIT_MS = 8_000L
private const val SWIPE_TO_EDGE_STOP_RATIO = 0.2f

// 采用 0-999 坐标
var lastMarker: ImageMarker? = null

data class Position(val x: Float, val y: Float)

private fun Int?.isMainDisplay(): Boolean = this == null || this == 0

private fun toRealX(x: Float): Float = x / 1000f * DisplayMetricsStore.width

private fun toRealY(y: Float): Float = y / 1000f * DisplayMetricsStore.height

fun repairXY(x: Float, y: Float, fn: String): Position {
    if (x !in 0f..999f || y !in 0f..999f) {
        uiError(
            fn,
            "pos [$x, $y] is out of bounds",
            "Normalize coordinates to [0, 999].",
            errorType = "RangeError"
        )
    }
    return Position(x, y)
}

private fun CapturedLayout.visibleText(): String =
    elements.asSequence().filter { !it.isOut }.joinToString("\n") { it.rendered }

private fun CapturedLayout.isReadable(onScreenText: String): Boolean =
    accessibilityReadable || onScreenText.length >= 16

private fun extractReadableUiText(fn: String, raw: CapturedLayout): String {
    val onScreenText = raw.visibleText()
    if (!raw.isReadable(onScreenText)) {
        uiError(fn, "No readable <ui> text on this screen", "Rely on the screenshot instead.")
    }
    return onScreenText
}

suspend fun screenshot(displayId: Int? = null): String {
    val isMainScreen = displayId.isMainDisplay()
    val capture: suspend () -> ParcelFileDescriptor? = {
        withContext(Dispatchers.IO) {
            InputControlUtils.captureScreen(displayId ?: 0)
        }
    }
    val pfd = (if (isMainScreen) SharedState.withOverlayHidden(capture) else capture()) ?: return ""

    return withContext(Dispatchers.Default) { readScreenshotPfd(pfd) }
}

/** 把截屏 SharedMemory 转为 dataUrl；失败返回空 */
internal fun readScreenshotPfd(pfd: ParcelFileDescriptor?): String {
    if (pfd == null) return ""
    var sharedMemory: SharedMemory? = null
    var buffer: ByteBuffer? = null
    try {
        sharedMemory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SharedMemory.fromFileDescriptor(pfd)
        } else {
            val constructor =
                SharedMemory::class.java.getDeclaredConstructor(FileDescriptor::class.java)
                    .apply { isAccessible = true }
            constructor.newInstance(pfd.fileDescriptor)
        }
        buffer = sharedMemory.mapReadOnly()
        val bytes = ByteArray(sharedMemory.size)
        buffer.get(bytes)
        if (bytes.isEmpty()) return ""
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    } catch (_: Exception) {
        return ""
    } finally {
        buffer?.let { runCatching { SharedMemory.unmap(it) } }
        sharedMemory?.let { runCatching { it.close() } }
        runCatching { pfd.close() }
    }
}

private val ACTIVITY_RECORD_BLOCK_REGEX = Regex("""ActivityRecord\{([^}]*)\}""")
private val RECORD_PKG_REGEX = Regex("""\bu\d+\s+([a-zA-Z0-9_.]+)/""")

suspend fun getCurrentPkgOrNull(displayId: Int? = null): String? {
    return try {
        val targetId = displayId ?: 0
        if (targetId < 0) return null
        val displayHeaderRegex = Regex("""^Display #$targetId\b""")
        val stdout = ShellExecutor.getInstance().execute("dumpsys activity activities").stdout
        var inTargetDisplay = false
        var topPkg: String? = null
        for (line in stdout.lineSequence()) {
            if (line.isEmpty()) continue
            val trimmed = line.trim()
            if (!line[0].isWhitespace() || trimmed.startsWith("Display #")) {
                if (inTargetDisplay) break
                inTargetDisplay = displayHeaderRegex.containsMatchIn(trimmed)
                continue
            }
            if (!inTargetDisplay) continue
            if (trimmed.startsWith("ResumedActivity:") && targetId != 0) break

            if ("ActivityRecord{" !in trimmed) continue
            val recordContent =
                ACTIVITY_RECORD_BLOCK_REGEX.find(trimmed)?.groupValues?.get(1) ?: continue
            if (recordContent.endsWith(" f")) continue
            val pkg = RECORD_PKG_REGEX.find(recordContent)?.groupValues?.get(1) ?: continue
            if (trimmed.startsWith("mResumedActivity:") || trimmed.startsWith("ResumedActivity:")) {
                return pkg
            }
            if (topPkg == null && trimmed.startsWith("* ")) {
                topPkg = pkg
            }
        }
        topPkg
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

suspend fun getCurrentPkg(displayId: Int? = null): String =
    getCurrentPkgOrNull(displayId) ?: "no app started\n$MESSAGE_USING_LAUNCH"

private suspend inline fun runScreenTouchAction(
    displayId: Int?,
    crossinline mainScreenAction: suspend () -> Unit,
    crossinline virtualDisplayAction: (Int) -> Unit
) {
    if (displayId.isMainDisplay()) {
        SharedState.withTouchThroughEnabled { mainScreenAction() }
    } else {
        virtualDisplayAction(displayId!!)
    }
}

private suspend fun performTap(
    x: Float, y: Float, displayId: Int?, fn: String, holdDurationMs: Long? = null
) {
    val pos = repairXY(x, y, fn)
    lastMarker = ImageMarker.Tap(pos.x, pos.y)
    val finalX = toRealX(pos.x)
    val finalY = toRealY(pos.y)
    runScreenTouchAction(displayId = displayId, mainScreenAction = {
        val cmd = if (holdDurationMs != null) {
            "input swipe $finalX $finalY $finalX $finalY $holdDurationMs"
        } else {
            "input tap $finalX $finalY"
        }
        ShellExecutor.getInstance().execute(cmd)
    }, virtualDisplayAction = { targetDisplayId ->
        if (holdDurationMs != null) {
            InputControlUtils.longPress(
                finalX.toInt(), finalY.toInt(), targetDisplayId, holdDurationMs
            )
        } else {
            InputControlUtils.tap(finalX.toInt(), finalY.toInt(), targetDisplayId)
        }
    })
}

private suspend fun performSwipe(
    pos1: Position, pos2: Position, displayId: Int?, durationMs: Long?
) {
    lastMarker = ImageMarker.Swipe(pos1.x, pos1.y, pos2.x, pos2.y)
    val rx1 = toRealX(pos1.x)
    val ry1 = toRealY(pos1.y)
    val rx2 = toRealX(pos2.x)
    val ry2 = toRealY(pos2.y)
    val finalDurationMs = durationMs ?: run {
        val distSq = (rx1 - rx2) * (rx1 - rx2) + (ry1 - ry2) * (ry1 - ry2)
        max(800f, min(distSq / 2000f, 1600f)).toLong()
    }
    runScreenTouchAction(displayId = displayId, mainScreenAction = {
        ShellExecutor.getInstance().execute("input swipe $rx1 $ry1 $rx2 $ry2 $finalDurationMs")
        ActionFeedback.noteSwipeMidShot(null) // 主屏为直线滑动，无中间截图
    }, virtualDisplayAction = { targetDisplayId ->
        val midShot = InputControlUtils.swipe(
            rx1.toInt(), ry1.toInt(), rx2.toInt(), ry2.toInt(), targetDisplayId, finalDurationMs
        )
        ActionFeedback.noteSwipeMidShot(midShot)
    })
}

suspend fun tap(x: Float, y: Float, displayId: Int? = null) {
    performTap(x, y, displayId, fn = "tap")
}

suspend fun longPress(
    x: Float, y: Float, seconds: Float, displayId: Int? = null
) {
    performTap(
        x = x,
        y = y,
        displayId = displayId,
        fn = "tap",
        holdDurationMs = (seconds * 1000).toLong().coerceAtLeast(1L)
    )
}

suspend fun swipe(
    x1: Float, y1: Float, x2: Float, y2: Float, displayId: Int? = null, durationMs: Long? = null
) {
    val pos1 = repairXY(x1, y1, "swipe")
    val pos2 = repairXY(x2, y2, "swipe")
    performSwipe(pos1, pos2, displayId, durationMs)
}

suspend fun type(txt: String, displayId: Int? = null, clear: Boolean = true) {
    if (displayId.isMainDisplay()) {
        if (!clear && txt.isEmpty()) return
        val suInstance = ShellExecutor.getInstance()
        if (clear) {
            suInstance.execute("am broadcast -a ADB_CLEAR_TEXT")
            if (txt.isEmpty()) return
            delay(200.milliseconds)
        }
        val encoded = Base64.encodeToString(txt.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        suInstance.execute("am broadcast -a ADB_INPUT_B64 --es msg $encoded")
    } else {
        if (!FloatingWindowService.performAutoInput(txt, displayId!!, clear)) {
            uiError(
                "type",
                "Failed to input text on virtual display",
                "Ensure accessibility service is enabled."
            )
        }
    }
}

private suspend fun captureReadableScreenText(
    fn: String, displayId: Int?, initialPackageName: String, fastMatchText: String? = null
): Pair<String, String> {
    var currentAppPackageName = initialPackageName
    var lastRaw: CapturedLayout? = null
    repeat(UNREADABLE_RETRY_COUNT) { attempt ->
        currentCoroutineContext().ensureActive()
        val raw = FloatingWindowService.getRawLayout(displayId, currentAppPackageName, false)
        val text = raw.visibleText()
        if ((fastMatchText != null && text.contains(
                fastMatchText, ignoreCase = true
            )) || raw.isReadable(text)
        ) {
            return text to currentAppPackageName
        }
        lastRaw = raw
        if (attempt < UNREADABLE_RETRY_COUNT - 1) {
            delay(UNREADABLE_RETRY_DELAY_MS.milliseconds)
            currentAppPackageName = getCurrentPkg(displayId)
        }
    }
    return extractReadableUiText(fn, lastRaw!!) to currentAppPackageName
}

suspend fun swipeUntil(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    txt: String,
    maxSwipes: Int = 10,
    displayId: Int? = null
): Boolean {
    val pos1 = repairXY(x1, y1, "swipeUntil")
    val pos2 = repairXY(x2, y2, "swipeUntil")
    var currentAppPackageName = getCurrentPkg(displayId)

    var swipesDone = 0
    var lastLayout = ""
    var stuckCount = 0

    while (swipesDone < maxSwipes) {
        currentCoroutineContext().ensureActive()
        val (onScreenText, resolvedPkg) = captureReadableScreenText(
            fn = "swipeUntil",
            displayId = displayId,
            initialPackageName = currentAppPackageName,
            fastMatchText = txt
        )
        currentAppPackageName = resolvedPkg
        if (onScreenText.contains(txt, ignoreCase = true)) {
            return true
        }
        if (onScreenText == lastLayout) {
            stuckCount++
            if (stuckCount >= 3) {
                return false
            }
        } else {
            stuckCount = 0
        }
        lastLayout = onScreenText

        performSwipe(pos1, pos2, displayId, durationMs = null)
        CPUFreq.waitForPageStable(packageName = currentAppPackageName, stableCount = 2)
        swipesDone++
    }

    val (finalText, _) = captureReadableScreenText(
        fn = "swipeUntil",
        displayId = displayId,
        initialPackageName = currentAppPackageName,
        fastMatchText = txt
    )
    return finalText.contains(txt, ignoreCase = true)
}

internal suspend fun swipeToEdgeInternal(
    maxSwipes: Int = 20,
    swipe: ImageMarker.Swipe,
    captureScreenshot: suspend () -> String,
    performSwipeAction: suspend () -> Unit
): Boolean {
    var swipesDone = 0
    var prevShot = captureScreenshot()

    while (swipesDone < maxSwipes) {
        currentCoroutineContext().ensureActive()
        performSwipeAction()
        val shot = captureScreenshot()
        val ratio = ActionFeedback.swipeMoveRatio(prevShot, shot, swipe)
        prevShot = shot
        if (ratio != null && ratio < SWIPE_TO_EDGE_STOP_RATIO) return true
        swipesDone++
    }
    return false
}

suspend fun swipeToEdge(
    x1: Float, y1: Float, x2: Float, y2: Float, maxSwipes: Int = 20, displayId: Int? = null
): Boolean {
    val pos1 = repairXY(x1, y1, "swipeToEdge")
    val pos2 = repairXY(x2, y2, "swipeToEdge")
    val currentAppPackageName = getCurrentPkg(displayId)
    val swipe = ImageMarker.Swipe(pos1.x, pos1.y, pos2.x, pos2.y)

    return try {
        swipeToEdgeInternal(
            maxSwipes = maxSwipes,
            swipe = swipe,
            captureScreenshot = { screenshot(displayId) },
            performSwipeAction = {
                performSwipe(pos1, pos2, displayId, durationMs = null)
                CPUFreq.waitForPageStable(packageName = currentAppPackageName, stableCount = 2)
            })
    } finally {
        lastMarker = null
    }
}

suspend fun enter(displayId: Int? = null) {
    if (displayId.isMainDisplay()) {
        ShellExecutor.getInstance().execute("input keyevent 66")
    } else {
        InputControlUtils.pressImeAction(displayId!!)
    }
}

internal data class ResolvedApp(
    val packageName: String, val appName: String, val isPackageName: Boolean
)

internal fun resolveAppInfo(fn: String, app: String): ResolvedApp {
    val trimmed = app.trim()
    if (pkgExist(trimmed)) {
        return ResolvedApp(
            packageName = trimmed, appName = getAppName(trimmed), isPackageName = true
        )
    }
    val packageName = getPackageName(trimmed) ?: uiError(fn, "'$app' does not exist")
    return ResolvedApp(
        packageName = packageName, appName = getAppName(packageName), isPackageName = false
    )
}

internal suspend fun resolveApp(fn: String, app: String): ResolvedApp {
    ensureAppsInit(SharedState.appContext)
    return resolveAppInfo(fn, app)
}

internal fun applyLaunchPriorityMapping(resolved: ResolvedApp, rawApp: String) {
    if (!resolved.isPackageName) {
        updatePriorityMapping(resolved.packageName, rawApp)
    }
}

suspend fun launch(
    app: String, displayId: Int? = null, onResolved: ((appName: String) -> Unit)? = null
) {
    lastMarker = null
    val resolved = resolveApp("launch", app)
    val displayAppName = if (!resolved.isPackageName) app else resolved.appName
    onResolved?.invoke(displayAppName)
    if (displayId != null) InputControlUtils.moveAppToDisplay(resolved.packageName, displayId)
    else ShellExecutor.getInstance()
        .execute("am start --display 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $(cmd package resolve-activity --brief ${resolved.packageName} | tail -n 1)")
    delay(400.milliseconds) // 等待应用启动
    applyLaunchPriorityMapping(resolved, app)
}

suspend fun forceStop(
    app: String, onResolved: ((appName: String) -> Unit)? = null
) {
    lastMarker = null
    val resolved = resolveApp("forceStop", app)
    onResolved?.invoke(resolved.appName)
    val res = ShellExecutor.getInstance().execute("am force-stop '${resolved.packageName}'")
    if (res.exitCode != 0 || res.stderr.contains("Error:", ignoreCase = true)) {
        uiError("forceStop", "Failed to force stop '$app' (${resolved.packageName})")
    }
    delay(200.milliseconds)
}

suspend fun openUrl(url: String, displayId: Int? = null) {
    lastMarker = null
    val formattedUrl = if ("://" !in url) "http://$url" else url
    val shellEscapedUrl = formattedUrl.replace("'", "'\\''")
    val displayFlag = if (!displayId.isMainDisplay()) "--display $displayId " else ""
    val cmd =
        "am start $displayFlag-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -f 0x10000000 -d '$shellEscapedUrl'"
    val res = ShellExecutor.getInstance().execute(cmd)
    if (res.exitCode != 0 || res.stderr.contains("Error:") || res.stdout.contains("Error:")) {
        uiError("openUrl", "No app can open '$formattedUrl'")
    }
}

suspend fun back(displayId: Int? = null) {
    lastMarker = null
    val command =
        if (displayId.isMainDisplay()) "input keyevent 4" else "input -d $displayId keyevent 4"
    ShellExecutor.getInstance().execute(command)
}

suspend fun sendKeyCodes(context: Context, keyCodes: IntArray, displayId: Int? = null) {
    if (keyCodes.isEmpty()) return
    val isMainScreen = displayId.isMainDisplay()
    if (keyCodes.size == 1) {
        val code = keyCodes[0]
        if (code == KeyEvent.KEYCODE_SLEEP) lastMarker = null
        when {
            code == KeyEvent.KEYCODE_ENTER -> enter(displayId)
            code == KeyEvent.KEYCODE_BACK -> back(displayId)
            isMainScreen -> ShellExecutor.getInstance().execute("input keyevent $code")
            else -> InputControlUtils.pressKey(code, displayId!!)
        }
        return
    }
    if (isMainScreen) {
        if (InputControlUtils.getClient()?.isAlive == true) {
            InputControlUtils.pressKeyCombo(keyCodes, 0)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ShellExecutor.getInstance()
                .execute("input keycombination ${keyCodes.joinToString(" ")}")
        } else {
            InputControlUtils.init(context)
            InputControlUtils.pressKeyCombo(keyCodes, 0)
        }
    } else {
        InputControlUtils.pressKeyCombo(keyCodes, displayId!!)
    }
}

suspend fun getClipboard(context: Context): String {
    val localText = withContext(Dispatchers.Main) {
        try {
            val targetCtx = FloatingWindowService.instance ?: context
            val cm = targetCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip != null) {
                if (clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(targetCtx)?.toString() ?: ""
                } else ""
            } else null
        } catch (_: Exception) {
            null
        }
    }
    if (localText != null) return localText
    InputControlUtils.init(context)
    return withContext(Dispatchers.IO) {
        InputControlUtils.getClipboardText()
    } ?: ""
}

suspend fun setClipboard(context: Context, text: String) {
    val localOk = withContext(Dispatchers.Main) {
        try {
            val targetCtx = FloatingWindowService.instance ?: context
            val cm = targetCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext false
            cm.setPrimaryClip(ClipData.newPlainText("text", text))
            true
        } catch (_: Exception) {
            false
        }
    }
    if (!localOk) {
        InputControlUtils.init(context)
        withContext(Dispatchers.IO) {
            InputControlUtils.setClipboardText(text)
        }
    }
}

suspend fun wait(seconds: Float, txt: String? = null, displayId: Int? = null): Boolean {
    var cachedPkg: String? = null
    var pollCount = 0
    return waitInternal(
        seconds = seconds, txt = txt, getLayout = {
            if (cachedPkg == null || pollCount % 4 == 0) {
                cachedPkg = getCurrentPkgOrNull(displayId)
            }
            pollCount++
            val pkg = cachedPkg ?: "no app started\n$MESSAGE_USING_LAUNCH"
            FloatingWindowService.getRawLayout(displayId, pkg, false)
        })
}

internal suspend fun waitInternal(
    seconds: Float,
    txt: String? = null,
    getLayout: suspend () -> CapturedLayout,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    delayMs: suspend (Long) -> Unit = { delay(it.milliseconds) }
): Boolean {
    val totalMs = (seconds * 1000).toLong().coerceIn(0L, 0x3f3f3f3fL)
    if (txt.isNullOrEmpty()) {
        if (totalMs > 0L) delayMs(totalMs)
        return true
    }

    val startMs = nowMs()
    var sawReadableUi = false

    while (true) {
        currentCoroutineContext().ensureActive()
        val fetchStartMs = nowMs()
        val raw = getLayout()
        val fetchCostMs = (nowMs() - fetchStartMs).coerceAtLeast(0L)

        val onScreenText = raw.visibleText()
        if (raw.isReadable(onScreenText)) {
            sawReadableUi = true
        }
        if (onScreenText.contains(txt, ignoreCase = true)) {
            return true
        }

        val remainingMs = totalMs - (nowMs() - startMs).coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            if (!sawReadableUi) {
                uiError(
                    "wait",
                    "No readable <ui> text on this screen",
                    "Rely on the screenshot instead."
                )
            }
            return false
        }
        val adaptiveIntervalMs =
            (fetchCostMs * 2).coerceIn(MIN_POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS)
        delayMs(min(adaptiveIntervalMs, remainingMs))
    }
}

internal suspend fun getLayoutAwaitingWebViewContent(
    displayId: Int?,
    packageName: String,
    cutLongTxt: Boolean = true,
    maxWaitMs: Long = WEBVIEW_CONTENT_MAX_WAIT_MS,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    delayMs: suspend (Long) -> Unit = { delay(it.milliseconds) }
): CapturedLayout {
    val totalMs = maxWaitMs.coerceIn(0L, 0x3f3f3f3fL)
    val startMs = nowMs()
    var lastFetchCostMs = 0L
    suspend fun fetch(): CapturedLayout {
        val fetchStartMs = nowMs()
        val raw = withContext(Dispatchers.IO) {
            FloatingWindowService.getRawLayout(displayId, packageName, cutLongTxt)
        }
        lastFetchCostMs = (nowMs() - fetchStartMs).coerceAtLeast(0L)
        return raw
    }

    var raw = fetch()
    while (raw.hasEmptyWebView) {
        currentCoroutineContext().ensureActive()
        val remainingMs = totalMs - (nowMs() - startMs).coerceAtLeast(0L)
        if (remainingMs <= 0L) break
        val adaptiveIntervalMs =
            (lastFetchCostMs * 2).coerceIn(MIN_POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS)
        delayMs(min(adaptiveIntervalMs, remainingMs))
        raw = fetch()
    }
    return raw
}

suspend fun waitForViewGone(view: View) {
    if (!view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE) {
        return
    }
    val vto = view.viewTreeObserver
    if (!vto.isAlive) return
    suspendCancellableCoroutine { cont ->
        var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
        var attachListener: View.OnAttachStateChangeListener? = null

        fun cleanup() {
            attachListener?.let { view.removeOnAttachStateChangeListener(it) }
            attachListener = null
            preDrawListener?.let { listener ->
                val currentVto = view.viewTreeObserver
                if (currentVto.isAlive) {
                    currentVto.removeOnPreDrawListener(listener)
                } else if (vto.isAlive) {
                    vto.removeOnPreDrawListener(listener)
                }
            }
            preDrawListener = null
        }

        preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (view.translationX == HIDDEN_TRANSLATION_X || !view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE) {
                cleanup()
                if (cont.isActive) {
                    cont.resume(Unit) {}
                }
            }
            true
        }
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                cleanup()
                if (cont.isActive) {
                    cont.resume(Unit) {}
                }
            }
        }
        vto.addOnPreDrawListener(preDrawListener)
        view.addOnAttachStateChangeListener(attachListener)
        view.invalidate()
        cont.invokeOnCancellation { cleanup() }
    }
}

suspend fun awaitFrame() = withContext(Dispatchers.Main.immediate) {
    suspendCancellableCoroutine { cont ->
        val choreographer = Choreographer.getInstance()
        val callback = Choreographer.FrameCallback {
            if (cont.isActive) {
                cont.resume(Unit) {}
            }
        }
        choreographer.postFrameCallback(callback)
        cont.invokeOnCancellation {
            choreographer.removeFrameCallback(callback)
        }
    }
}