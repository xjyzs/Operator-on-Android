package com.xjyzs.operator.utils.execute

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Base64
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import com.xjyzs.operator.FloatingWindowService
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ImageMarker
import com.xjyzs.operator.utils.data.SharedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

const val MIN_DELAY_TIME_MILLISECOND = 1500 // 内置的通用最小等待时间
const val SHORT_DELAY_TIME_MILLISECOND = 500 // 内置的短等待时间

// 采用 0-999 坐标
var lastMarker: ImageMarker? = null

suspend fun screenshot(displayId: Int? = null): String {
    val isMainScreen = (displayId == null || displayId == 0)

    val capture: suspend () -> ParcelFileDescriptor? = {
        withContext(Dispatchers.IO) {
            InputControlUtils.captureScreen(displayId ?: 0)
        }
    }
    val pfd = (if (isMainScreen) SharedState.withOverlayHidden(capture) else capture()) ?: return ""

    return withContext(Dispatchers.Default) {
        try {
            val sharedMemory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SharedMemory.fromFileDescriptor(pfd)
            } else {
                val constructor =
                    SharedMemory::class.java.getDeclaredConstructor(FileDescriptor::class.java)
                        .apply { isAccessible = true }
                constructor.newInstance(pfd.fileDescriptor)
            }
            val buffer = sharedMemory.mapReadOnly()
            val bytes = ByteArray(sharedMemory.size)
            buffer.get(bytes)
            SharedMemory.unmap(buffer)
            sharedMemory.close()
            if (bytes.isEmpty()) return@withContext ""

            "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (e: Exception) {
            ""
        } finally {
            pfd.close()
        }
    }
}

suspend fun getCurrentPkg(displayId: Int? = null): String {
    val command =
        if (displayId != null) "dumpsys activity activities | awk -v id=\"$displayId\" '\$0 ~ \"Display #\" id { flag = 1; next } \$0 ~ \"Display #[0-9]+\" { flag = 0 } flag && /ActivityRecord/ { print; exit }' | grep -oE '[a-zA-Z0-9._]+\\/[a-zA-Z0-9._]+' | head -n 1 | cut -d'/' -f1"
        else "dumpsys window | grep mCurrentFocus | grep -oE '[a-zA-Z0-9._]+\\/[a-zA-Z0-9._]+' | head -n 1 | cut -d'/' -f1"
    try {
        val executor = ShellExecutor.getInstance()
        val result = executor.execute(command)
        val packageName = result.stdout.trim().ifEmpty { null }
        return packageName ?: "系统桌面\n请先用Launch启动应用"
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return "系统桌面\n请先用Launch启动应用"
}

data class Position(val x: Float, val y: Float)

suspend fun tap(context: Context, x: Float, y: Float, displayId: Int? = null) {
    val pos = repairXY(x, y)
    val isMainScreen = (displayId == null || displayId == 0)
    lastMarker = ImageMarker.Tap(pos.x, pos.y)
    val finalX = toRealX(pos.x)
    val finalY = toRealY(pos.y)
    val doOperation: suspend () -> Unit = {
        ShellExecutor.getInstance().execute("input tap $finalX $finalY")
    }
    if (isMainScreen) SharedState.withTouchThroughEnabled(doOperation)
    else {
        InputControlUtils.tap(finalX.toInt(), finalY.toInt(), displayId)
    }
    if (isMainScreen) context.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH"))
}

suspend fun swipe(
    context: Context, x1: Float, y1: Float, x2: Float, y2: Float, displayId: Int? = null
) {
    val pos1 = repairXY(x1, y1)
    val pos2 = repairXY(x2, y2)
    val isMainScreen = (displayId == null || displayId == 0)
    lastMarker = ImageMarker.Swipe(pos1.x, pos1.y, pos2.x, pos2.y)
    val x1 = toRealX(pos1.x)
    val y1 = toRealY(pos1.y)
    val x2 = toRealX(pos2.x)
    val y2 = toRealY(pos2.y)
    val distSq = (x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2)
    val durationMs = max(1000f, min(distSq / 1000, 2000f)).toLong()
    val doOperation: suspend () -> Unit = {
        ShellExecutor.getInstance().execute("input swipe $x1 $y1 $x2 $y2 $durationMs")
    }
    if (isMainScreen) SharedState.withTouchThroughEnabled(doOperation)
    else {
        InputControlUtils.swipe(
            x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt(), displayId, durationMs
        )
    }
    if (isMainScreen) context.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH"))
}

suspend fun type(txt: String, displayId: Int? = null) {
    lastMarker = null
    if (displayId == null || displayId == 0) {
        val suInstance = ShellExecutor.getInstance()
        suInstance.execute("am broadcast -a ADB_CLEAR_TEXT")
        delay(200.milliseconds)
        suInstance.execute(
            "am broadcast -a ADB_INPUT_B64 --es msg ${
                Base64.encodeToString(txt.toByteArray(), Base64.NO_WRAP)
            }"
        )
    } else {
        FloatingWindowService.performAutoInput(txt, displayId)
    }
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
) {
    if (maxSwipes < 1) throw IllegalArgumentException("至少滑动1次")
    val pos1 = repairXY(x1, y1)
    val pos2 = repairXY(x2, y2)
    val isMainScreen = (displayId == null || displayId == 0)
    var swipesLast = maxSwipes
    val currentAppPackageName = getCurrentPkg(displayId)
    var lastLayout = ""
    var stuckCount = 0
    while (swipesLast > 0) {
        val layout = FloatingWindowService.getLayout(displayId, currentAppPackageName, false)
        if (!layout.accessibilityReadable && extractAfterLine(
                layout.layout, "App:"
            ).length < 16
        ) throw IllegalArgumentException("screen_layout无有效文字")
        if (layout.layout.contains(txt, ignoreCase = true)) {
            AgentController.setToolResult("已找到目标内容,共滑动${maxSwipes - swipesLast}次")
            break
        }
        if (layout.layout == lastLayout) {
            stuckCount++
            if (stuckCount >= 3) {
                val times = maxSwipes - swipesLast
                throw IllegalArgumentException("最后3次滑动未引起screen_layout变化,共滑动${times}次")
            }
        } else stuckCount = 0
        lastLayout = layout.layout

        lastMarker = ImageMarker.Swipe(pos1.x, pos1.y, pos2.x, pos2.y)
        val x1 = toRealX(pos1.x)
        val y1 = toRealY(pos1.y)
        val x2 = toRealX(pos2.x)
        val y2 = toRealY(pos2.y)
        val distSq = (x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2)
        val durationMs = max(1000f, min(distSq / 1000, 2000f)).toLong()
        val doOperation: suspend () -> Unit = {
            ShellExecutor.getInstance().execute("input swipe $x1 $y1 $x2 $y2 $durationMs")
        }
        if (isMainScreen) SharedState.withTouchThroughEnabled(doOperation)
        else {
            InputControlUtils.swipe(
                x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt(), displayId, durationMs
            )
        }
        if (isMainScreen) context.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH"))
        CPUFreq.waitForPageStable(packageName = currentAppPackageName, stableCount = 2)
        swipesLast--
    }
    if (swipesLast == 0) throw IllegalArgumentException("已滑动${maxSwipes}次,未找到目标内容")
}

suspend fun enter(displayId: Int? = null) {
    lastMarker = null
    if (displayId == null || displayId == 0) {
        ShellExecutor.getInstance().execute("input keyevent 66")
    } else InputControlUtils.pressImeAction(displayId)
}

suspend fun launch(app: String, displayId: Int? = null) {
    lastMarker = null
    ensureAppsInit(SharedState.appContext)
    var packageName = getPackageName(app)
    if (packageName == null) if (!pkgExist(app)) throw IllegalArgumentException("未找到应用:$app")
    else packageName = app
    if (displayId != null) InputControlUtils.moveAppToDisplay(packageName, displayId)
    else ShellExecutor.getInstance()
        .execute("am start --display 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $(cmd package resolve-activity --brief $packageName | tail -n 1)")
    delay(400.milliseconds) // 等待应用启动
    updatePriorityMapping(packageName, app)
}

suspend fun openUrl(url: String, displayId: Int? = null) {
    lastMarker = null
    val formattedUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) {
        "http://$url"
    } else url

    val escapedUrl = formattedUrl.replace("&", "\\&")

    val cmd =
        "am start " + if (displayId != null) "--display $displayId" else "" + "-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -f 0x10000000 " + // FLAG_ACTIVITY_NEW_TASK
                "-d '$escapedUrl'"

    ShellExecutor.getInstance().execute(cmd)
}

suspend fun back(displayId: Int? = null) {
    lastMarker = null
    val command = if (displayId != null) "input -d $displayId keyevent 4" else "input keyevent 4"
    ShellExecutor.getInstance().execute(command)
}

suspend fun wait(seconds: Float) {
    if (seconds * 1000 > MIN_DELAY_TIME_MILLISECOND * 2) delay(
        (seconds * 1000 - 2 * MIN_DELAY_TIME_MILLISECOND).toLong()
            .coerceIn(1, 0x3f3f3f3f).milliseconds
    )
}

suspend fun home(displayId: Int? = null) {
    lastMarker = null
    val command =
        if (displayId != null) "input -d $displayId keyevent KEYCODE_HOME" else "input keyevent KEYCODE_HOME"
    ShellExecutor.getInstance().execute(command)
}

suspend fun longPress(
    context: Context, x: Float, y: Float, seconds: Float, displayId: Int? = null
) {
    val pos = repairXY(x, y)
    val isMainScreen = (displayId == null || displayId == 0)
    lastMarker = ImageMarker.Tap(pos.x, pos.y)
    val finalX = toRealX(pos.x)
    val finalY = toRealY(pos.y)
    val doOperation: suspend () -> Unit = {
        ShellExecutor.getInstance()
            .execute("input swipe $finalX $finalY $finalX $finalY ${(seconds * 1000).toLong()}")
    }
    if (isMainScreen) SharedState.withTouchThroughEnabled(doOperation)
    else {
        InputControlUtils.longPress(
            finalX.toInt(), finalY.toInt(), displayId, (seconds * 1000).toLong()
        )
    }
    if (isMainScreen) context.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH"))
}

suspend fun doubleTap(context: Context, x: Float, y: Float, displayId: Int? = null) {
    val pos = repairXY(x, y)
    val isMainScreen = (displayId == null || displayId == 0)
    lastMarker = ImageMarker.Tap(pos.x, pos.y)
    val finalX = toRealX(pos.x)
    val finalY = toRealY(pos.y)
    val doOperation: suspend () -> Unit = {
        ShellExecutor.getInstance().execute("input tap $finalX $finalY")
        delay(100.milliseconds)
        ShellExecutor.getInstance().execute("input tap $finalX $finalY")
    }
    if (isMainScreen) {
        SharedState.withTouchThroughEnabled(doOperation)
    } else {
        InputControlUtils.doubleTap(finalX.toInt(), finalY.toInt(), displayId)
    }
    if (isMainScreen) context.sendBroadcast(Intent("ACTION_DISABLE_TOUCH_THROUGH"))
}

suspend fun waitForTouchThroughEnabled(view: View) {
    if (!view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE) {
        return
    }
    val params = view.layoutParams as? WindowManager.LayoutParams ?: return
    if (params.flags and FLAG_NOT_TOUCHABLE != 0) return
    val vto = view.viewTreeObserver
    if (!vto.isAlive) return
    suspendCancellableCoroutine { cont ->
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (params.flags and FLAG_NOT_TOUCHABLE != 0 || !view.isAttachedToWindow) {
                    val currentVto = view.viewTreeObserver
                    if (currentVto.isAlive) {
                        currentVto.removeOnGlobalLayoutListener(this)
                    } else if (vto.isAlive) {
                        vto.removeOnGlobalLayoutListener(this)
                    }
                    if (cont.isActive) {
                        cont.resume(Unit) {}
                    }
                }
            }
        }
        vto.addOnGlobalLayoutListener(listener)
        cont.invokeOnCancellation {
            val currentVto = view.viewTreeObserver
            if (currentVto.isAlive) {
                currentVto.removeOnGlobalLayoutListener(listener)
            } else if (vto.isAlive) {
                vto.removeOnGlobalLayoutListener(listener)
            }
        }
        val wm = view.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        params.flags = params.flags or FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(view, params)
        view.requestLayout()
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

        preDrawListener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (view.translationX == 114514f || !view.isAttachedToWindow || view.visibility != View.VISIBLE) {
                    cleanup()
                    if (cont.isActive) {
                        cont.resume(Unit) {}
                    }
                }
                return true
            }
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

private fun toRealX(x: Float): Float {
    return x / 1000 * DisplayMetricsStore.width
}

private fun toRealY(y: Float): Float {
    return y / 1000 * DisplayMetricsStore.height
}

fun extractAfterLine(text: String, marker: String): String {
    val idx = text.indexOf(marker)
    if (idx < 0) return ""
    val lineEnd = text.indexOf('\n', idx + marker.length)
    return if (lineEnd < 0) "" else text.substring(lineEnd + 1)
}

fun repairXY(x: Float, y: Float): Position {
    var x = x
    var y = y
    if (x in 1000.0..9999.0 || y in 1000.0..9999.0) {
        AgentController.setToolResult("warning:坐标范围应在[0,999]内,已自动除以10")
        x /= 10
        y /= 10
    } else if (x > 999 || y > 999 || x < 0 || y < 0) throw IllegalArgumentException("坐标范围应在[0,999]内")
    else if (x < 1 && y < 1 && x != 0f && y != 0f) {
        AgentController.setToolResult("warning:坐标范围应在[0,999]内,已自动乘1000")
        x *= 1000
        y *= 1000
    }
    return Position(x, y)
}