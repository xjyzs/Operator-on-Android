package com.xjyzs.operator.utils.execute

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Base64
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ImageMarker
import com.xjyzs.operator.utils.data.SharedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds

const val MIN_DELAY_TIME_MILLISECOND = 1500 // 内置的通用最小等待时间
const val SHORT_DELAY_TIME_MILLISECOND = 500 // 内置的短等待时间

const val MESSAGE_USING_LAUNCH = "Use launch() to launch apps"
private const val MIN_POLL_INTERVAL_MS = 250L
private const val MAX_POLL_INTERVAL_MS = 1200L
private const val UNREADABLE_RETRY_COUNT = 3
private const val UNREADABLE_RETRY_DELAY_MS = 200L
private val COMPONENT_PKG_REGEX = Regex("""([a-zA-Z0-9._]+)/[a-zA-Z0-9._$]+""")

// 采用 0-999 坐标
var lastMarker: ImageMarker? = null

data class Position(val x: Float, val y: Float)

private fun Int?.isMainDisplay(): Boolean = this == null || this == 0

private fun toRealX(x: Float): Float = x / 1000f * DisplayMetricsStore.width

private fun toRealY(y: Float): Float = y / 1000f * DisplayMetricsStore.height

fun repairXY(x: Float, y: Float, fn: String): Position {
    if (x !in 0f..999f || y !in 0f..999f) {
        uiError(fn, "pos [$x, $y] is out of bounds", "Normalize coordinates to [0, 999].")
    }
    return Position(x, y)
}

private suspend fun ensureInputControlClient(context: Context) {
    if (InputControlUtils.getClient()?.isAlive != true) {
        InputControlUtils.init(context)
    }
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

    return withContext(Dispatchers.Default) {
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
            if (bytes.isEmpty()) return@withContext ""

            "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        } finally {
            buffer?.let { runCatching { SharedMemory.unmap(it) } }
            sharedMemory?.let { runCatching { it.close() } }
            runCatching { pfd.close() }
        }
    }
}

suspend fun getCurrentPkgOrNull(displayId: Int? = null): String? {
    return try {
        val executor = ShellExecutor.getInstance()
        if (displayId.isMainDisplay()) {
            val stdout =
                executor.execute("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'").stdout
            val targetLine = stdout.lineSequence().firstOrNull {
                "mCurrentFocus" in it && COMPONENT_PKG_REGEX.containsMatchIn(it)
            } ?: stdout.lineSequence().firstOrNull {
                "mFocusedApp" in it && COMPONENT_PKG_REGEX.containsMatchIn(it)
            } ?: return null
            COMPONENT_PKG_REGEX.find(targetLine)?.groupValues?.get(1)
        } else {
            val stdout = executor.execute("dumpsys activity activities").stdout
            var inTargetDisplay = false
            val displayHeader = "Display #$displayId"
            for (line in stdout.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("Display #")) {
                    if (inTargetDisplay) break
                    inTargetDisplay =
                        trimmed.startsWith(displayHeader) && (trimmed.length == displayHeader.length || !trimmed[displayHeader.length].isDigit())
                } else if (inTargetDisplay) {
                    if (trimmed.startsWith("ResumedActivity:") || trimmed.startsWith("mResumedActivity:") || trimmed.startsWith(
                            "mFocusedApp:"
                        ) || trimmed.startsWith("mLastPausedActivity:") || trimmed.startsWith("KeyguardController:")
                    ) {
                        break
                    }
                    if ("Hist " in trimmed && "ActivityRecord" in trimmed && "finishing" !in trimmed) {
                        val pkg = COMPONENT_PKG_REGEX.find(trimmed)?.groupValues?.get(1)
                        if (pkg != null) return pkg
                    }
                }
            }
            null
        }
    } catch (_: Exception) {
        null
    }
}

suspend fun getCurrentPkg(displayId: Int? = null): String =
    getCurrentPkgOrNull(displayId) ?: "no app started\n$MESSAGE_USING_LAUNCH"

private suspend inline fun runScreenTouchAction(
    context: Context,
    displayId: Int?,
    crossinline mainScreenAction: suspend () -> Unit,
    crossinline virtualDisplayAction: (Int) -> Unit
) {
    if (displayId.isMainDisplay()) {
        try {
            SharedState.withTouchThroughEnabled { mainScreenAction() }
        } finally {
            SharedState.disableTouchThrough()
            context.sendBroadcast(
                Intent("ACTION_DISABLE_TOUCH_THROUGH").setPackage(context.packageName)
            )
        }
    } else {
        virtualDisplayAction(displayId!!)
    }
}

private suspend fun performTap(
    context: Context, x: Float, y: Float, displayId: Int?, fn: String, holdDurationMs: Long? = null
) {
    val pos = repairXY(x, y, fn)
    lastMarker = ImageMarker.Tap(pos.x, pos.y)
    val finalX = toRealX(pos.x)
    val finalY = toRealY(pos.y)
    runScreenTouchAction(context = context, displayId = displayId, mainScreenAction = {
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
    context: Context, pos1: Position, pos2: Position, displayId: Int?, durationMs: Long?
) {
    lastMarker = ImageMarker.Swipe(pos1.x, pos1.y, pos2.x, pos2.y)
    val rx1 = toRealX(pos1.x)
    val ry1 = toRealY(pos1.y)
    val rx2 = toRealX(pos2.x)
    val ry2 = toRealY(pos2.y)
    val finalDurationMs = durationMs ?: run {
        val distSq = (rx1 - rx2) * (rx1 - rx2) + (ry1 - ry2) * (ry1 - ry2)
        max(1000f, min(distSq / 1000f, 2000f)).toLong()
    }
    runScreenTouchAction(context = context, displayId = displayId, mainScreenAction = {
        ShellExecutor.getInstance().execute("input swipe $rx1 $ry1 $rx2 $ry2 $finalDurationMs")
    }, virtualDisplayAction = { targetDisplayId ->
        InputControlUtils.swipe(
            rx1.toInt(), ry1.toInt(), rx2.toInt(), ry2.toInt(), targetDisplayId, finalDurationMs
        )
    })
}

suspend fun tap(context: Context, x: Float, y: Float, displayId: Int? = null) {
    performTap(context, x, y, displayId, fn = "tap")
}

suspend fun longPress(
    context: Context, x: Float, y: Float, seconds: Float, displayId: Int? = null
) {
    performTap(
        context = context,
        x = x,
        y = y,
        displayId = displayId,
        fn = "longPress",
        holdDurationMs = (seconds * 1000).toLong().coerceAtLeast(1L)
    )
}

suspend fun swipe(
    context: Context,
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    displayId: Int? = null,
    durationMs: Long? = null
) {
    val pos1 = repairXY(x1, y1, "swipe")
    val pos2 = repairXY(x2, y2, "swipe")
    performSwipe(context, pos1, pos2, displayId, durationMs)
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
        FloatingWindowService.performAutoInput(txt, displayId!!, clear)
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
    context: Context,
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
            AgentController.recordToolNote("Found '$txt', swipe count: $swipesDone")
            return true
        }
        if (onScreenText == lastLayout) {
            stuckCount++
            if (stuckCount >= 3) {
                AgentController.recordToolNote("Not found (reached end after $swipesDone swipes)")
                return false
            }
        } else {
            stuckCount = 0
        }
        lastLayout = onScreenText

        performSwipe(context, pos1, pos2, displayId, durationMs = null)
        CPUFreq.waitForPageStable(packageName = currentAppPackageName, stableCount = 2)
        swipesDone++
    }

    val (finalText, _) = captureReadableScreenText(
        fn = "swipeUntil",
        displayId = displayId,
        initialPackageName = currentAppPackageName,
        fastMatchText = txt
    )
    if (finalText.contains(txt, ignoreCase = true)) {
        AgentController.recordToolNote("Found '$txt', swipe count: $maxSwipes")
        return true
    }
    AgentController.recordToolNote("Not found (reached maxSwipes=$maxSwipes)")
    return false
}

internal suspend fun swipeToEdgeInternal(
    maxSwipes: Int = 20,
    captureScreenText: suspend () -> String,
    performSwipeAction: suspend () -> Unit,
    recordNote: (String) -> Unit = { AgentController.recordToolNote(it) }
): Boolean {
    var swipesDone = 0
    var lastLayout = ""
    var stuckCount = 0

    while (swipesDone < maxSwipes) {
        currentCoroutineContext().ensureActive()
        val onScreenText = captureScreenText()
        if (onScreenText == lastLayout) {
            stuckCount++
            if (stuckCount >= 3) {
                recordNote("Reached edge after ${(swipesDone - 3).coerceIn(0..maxSwipes)} swipes")
                return true
            }
        } else {
            stuckCount = 0
        }
        lastLayout = onScreenText

        performSwipeAction()
        swipesDone++
    }

    val finalText = captureScreenText()
    if (finalText == lastLayout && stuckCount + 1 >= 3) {
        recordNote("Reached edge after $maxSwipes swipes")
        return true
    }
    recordNote("Did not reach edge (reached maxSwipes=$maxSwipes)")
    return false
}

suspend fun swipeToEdge(
    context: Context,
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    maxSwipes: Int = 20,
    displayId: Int? = null
): Boolean {
    val pos1 = repairXY(x1, y1, "swipeToEdge")
    val pos2 = repairXY(x2, y2, "swipeToEdge")
    var currentAppPackageName = getCurrentPkg(displayId)

    return swipeToEdgeInternal(maxSwipes = maxSwipes, captureScreenText = {
        val (text, resolvedPkg) = captureReadableScreenText(
            fn = "swipeToEdge", displayId = displayId, initialPackageName = currentAppPackageName
        )
        currentAppPackageName = resolvedPkg
        text
    }, performSwipeAction = {
        performSwipe(context, pos1, pos2, displayId, durationMs = null)
        CPUFreq.waitForPageStable(packageName = currentAppPackageName, stableCount = 2)
    })
}

suspend fun enter(displayId: Int? = null) {
    if (displayId.isMainDisplay()) {
        ShellExecutor.getInstance().execute("input keyevent 66")
    } else {
        InputControlUtils.pressImeAction(displayId!!)
    }
}

private suspend fun resolveAppPackage(app: String): String {
    ensureAppsInit(SharedState.appContext)
    return getPackageName(app)
        ?: if (pkgExist(app)) app else throw IllegalArgumentException("$app does not exist")
}

suspend fun launch(app: String, displayId: Int? = null) {
    lastMarker = null
    val packageName = resolveAppPackage(app)
    if (displayId != null) InputControlUtils.moveAppToDisplay(packageName, displayId)
    else ShellExecutor.getInstance()
        .execute("am start --display 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $(cmd package resolve-activity --brief $packageName | tail -n 1)")
    delay(400.milliseconds) // 等待应用启动
    updatePriorityMapping(packageName, app)
}

suspend fun forceStop(app: String) {
    lastMarker = null
    val packageName = resolveAppPackage(app)
    val res = ShellExecutor.getInstance().execute("am force-stop '$packageName'")
    if (res.exitCode != 0 || res.stderr.contains("Error:", ignoreCase = true)) {
        uiError("forceStop", "Failed to force stop '$app' ($packageName)")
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
            ensureInputControlClient(context)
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
    ensureInputControlClient(context)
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
        ensureInputControlClient(context)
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
            if (view.translationX == 114514f || !view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE) {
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