package com.xjyzs.operator.utils

import android.content.Context
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Surface
import com.xjyzs.operator.remote.InputControlClient
import com.xjyzs.operator.remote.RemoteServiceLauncher
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.execute.readScreenshotPfd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

object InputControlUtils {
    @Volatile
    private var client: InputControlClient? = null

    @Volatile
    var displayId: Int = -1
        private set
    private var backgroundReader: ImageReader? = null
    private const val MID_SHOT_JOIN_TIMEOUT_MS = 2_000L

    suspend fun init(context: Context) {
        if (client?.isAlive == true) return
        if (!RemoteServiceLauncher.isServiceAlive()) {
            val ok = RemoteServiceLauncher.launch(context)
            if (!ok) return
        }
        client = InputControlClient.connect(retries = 10, delayMs = 500)
    }

    fun release() {
        releaseVirtualDisplay()
        client?.destroy(); client = null
    }

    @Synchronized
    fun downSync(x: Int, y: Int, displayId: Int) {
        client?.downSync(x, y, displayId)
    }

    @Synchronized
    fun moveSync(x: Int, y: Int, displayId: Int) {
        client?.moveSync(x, y, displayId)
    }

    @Synchronized
    fun upSync(x: Int, y: Int, displayId: Int) {
        client?.upSync(x, y, displayId)
    }

    @Synchronized
    fun pressImeAction(displayId: Int) {
        client?.pressImeAction(displayId)
    }

    @Synchronized
    fun pasteShortcut(displayId: Int) {
        client?.pasteShortcut(displayId)
    }

    @Synchronized
    fun pressKey(keyCode: Int, displayId: Int) {
        client?.pressKey(keyCode, displayId)
    }

    @Synchronized
    fun pressKeyCombo(keyCodes: IntArray, displayId: Int) {
        client?.pressKeyCombo(keyCodes, displayId)
    }

    fun getClipboardText(): String? = getClient()?.getClipboardText()

    fun setClipboardText(text: String): Boolean =
        getClient()?.setClipboardText(text)?.isSuccess == true

    @Synchronized
    fun releaseVirtualDisplay(displayId: Int = this.displayId) {
        if (displayId != -1) {
            client?.releaseVirtualDisplay(displayId)
        }
        if (displayId == this.displayId) {
            this.displayId = -1
            backgroundReader?.close()
            backgroundReader = null
            DisplayMetricsStore.vdWidth = 0
            DisplayMetricsStore.vdHeight = 0
        }
    }

    @Synchronized
    fun createVirtualDisplay(
        width: Int, height: Int, densityDpi: Int
    ): Int {
        if (displayId != -1 && backgroundReader != null) {
            client?.setVirtualDisplaySurface(displayId, backgroundReader!!.surface)
            return displayId
        }
        backgroundReader?.close()
        backgroundReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                try {
                    reader.acquireLatestImage()?.close()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }, Handler(Looper.getMainLooper()))
        }

        val createdId = client?.createVirtualDisplay(
            backgroundReader!!.surface, width, height, densityDpi
        ) ?: -1
        if (createdId <= 0) {
            displayId = -1
            backgroundReader?.close()
            backgroundReader = null
            DisplayMetricsStore.vdWidth = 0
            DisplayMetricsStore.vdHeight = 0
        } else {
            displayId = createdId
            DisplayMetricsStore.vdWidth = width
            DisplayMetricsStore.vdHeight = height
        }
        return displayId
    }

    /** 切换虚拟屏到前台 Compose 渲染 */
    @Synchronized
    fun attachSurfaceToVirtualDisplay(surface: Surface) {
        if (displayId != -1) client?.setVirtualDisplaySurface(
            displayId, surface
        )
    }

    /** Compose 退出时，把虚拟屏重新挂回后台，防止应用被杀 */
    @Synchronized
    fun detachSurfaceFromVirtualDisplay() {
        if (displayId != -1 && backgroundReader != null) {
            client?.setVirtualDisplaySurface(displayId, backgroundReader!!.surface)
        }
    }

    /** 弧形滑动时在垂直偏移量最大处截取一张中间截图，返回其 dataUrl；未截取或失败时为 null */
    fun swipe(
        startX: Int, startY: Int, endX: Int, endY: Int, displayId: Int, durationMs: Long = 1400L
    ): String? {
        val random = Random.Default
        val dx = (endX - startX).toDouble()
        val dy = (endY - startY).toDouble()
        val targetX = endX.toDouble()
        val targetY = endY.toDouble()

        // 统一弯曲方向，控制点前密后疏
        val arcSign = if (random.nextBoolean()) 1.0 else -1.0
        val bend = random.nextDouble(0.04, 0.12) * arcSign
        val perpX = -dy * bend
        val perpY = dx * bend

        val ctrl1X = startX + dx * random.nextDouble(0.22, 0.32) + perpX
        val ctrl1Y = startY + dy * random.nextDouble(0.22, 0.32) + perpY
        val ctrl2X = startX + dx * random.nextDouble(0.72, 0.85) + perpX * 0.35
        val ctrl2Y = startY + dy * random.nextDouble(0.72, 0.85) + perpY * 0.35

        // 曲线垂直偏移量最大的时刻截一张图
        val peakT = findPeakOffsetProgress(
            startX.toDouble(), startY.toDouble(), targetX, targetY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y
        )
        var midShot: String? = null
        var shotThread: Thread? = null

        val safeDuration = durationMs.coerceAtLeast(120L)
        val dwellRatio = random.nextDouble(0.18, 0.24)
        val dwellDurationMs = (safeDuration * dwellRatio).toLong().coerceIn(50L, 180L)
        val moveDurationMs = (safeDuration - dwellDurationMs).coerceAtLeast(60L)

        // 非对称速度曲线参数
        val peakTime = random.nextDouble(0.18, 0.26)
        val decelPower = random.nextDouble(2.8, 3.6)

        // 微颤参数
        val freq1 = random.nextDouble(6.5, 10.5) * 2.0 * PI
        val freq2 = random.nextDouble(12.0, 17.0) * 2.0 * PI
        val phaseX1 = random.nextDouble(0.0, 2.0 * PI)
        val phaseX2 = random.nextDouble(0.0, 2.0 * PI)
        val phaseY1 = random.nextDouble(0.0, 2.0 * PI)
        val phaseY2 = random.nextDouble(0.0, 2.0 * PI)
        val dwellAmp = random.nextDouble(0.5, 1.6) // 停留初期的晃动幅度

        val baseIntervalMs = random.nextLong(9L, 13L)
        val startTime = System.currentTimeMillis()

        var lastX = startX
        var lastY = startY
        downSync(lastX, lastY, displayId)

        while (true) {
            val elapsed = System.currentTimeMillis() - startTime
            if (elapsed >= safeDuration) break

            val elapsedSec = elapsed / 1000.0
            val rawT = (elapsed.toDouble() / moveDurationMs).coerceIn(0.0, 1.0)

            val progress = easeFastOutSlowIn(rawT, peakTime, decelPower)
            if (peakT >= 0.0 && shotThread == null && progress >= peakT) {
                shotThread = Thread { midShot = captureMidShot(displayId) }.apply {
                    isDaemon = true
                }
                shotThread.start()
            }
            val bx = cubicBezier(progress, startX.toDouble(), ctrl1X, ctrl2X, targetX)
            val by = cubicBezier(progress, startY.toDouble(), ctrl1Y, ctrl2Y, targetY)
            val wobbleEnvelope = when {
                rawT < 0.7 -> 0.4 * sin((rawT / 0.7) * PI)
                elapsed < moveDurationMs -> {
                    val blend = (rawT - 0.7) / 0.3
                    0.4 * (1.0 - blend) + dwellAmp * blend
                }

                else -> {
                    val dwellT =
                        ((elapsed - moveDurationMs).toDouble() / dwellDurationMs).coerceIn(0.0, 1.0)
                    if (dwellT < 0.6) {
                        dwellAmp
                    } else {
                        val settleT = (dwellT - 0.6) / 0.4
                        dwellAmp * (1.0 - settleT) * (1.0 - settleT)
                    }
                }
            }

            val wobbleX =
                (0.65 * sin(elapsedSec * freq1 + phaseX1) + 0.35 * sin(elapsedSec * freq2 + phaseX2)) * wobbleEnvelope
            val wobbleY =
                (0.65 * sin(elapsedSec * freq1 + phaseY1) + 0.35 * sin(elapsedSec * freq2 + phaseY2)) * wobbleEnvelope

            val curX = (bx + wobbleX).roundToInt()
            val curY = (by + wobbleY).roundToInt()

            if (curX != lastX || curY != lastY) {
                moveSync(curX, curY, displayId)
                lastX = curX
                lastY = curY
            }

            val jitterSleep = (baseIntervalMs + random.nextLong(-2L, 3L)).coerceAtLeast(4L)
            val remaining = safeDuration - (System.currentTimeMillis() - startTime)
            if (remaining > 0) {
                Thread.sleep(minOf(jitterSleep, remaining))
            }
        }
        if (lastX != endX || lastY != endY) {
            moveSync(endX, endY, displayId)
        }
        upSync(endX, endY, displayId)
        shotThread?.join(MID_SHOT_JOIN_TIMEOUT_MS)
        return midShot
    }

    /** 采样贝塞尔曲线，返回垂直偏移量（相对起点到终点连线）最大的参数 t；起终点重合时返回 -1 */
    private fun findPeakOffsetProgress(
        x0: Double,
        y0: Double,
        x3: Double,
        y3: Double,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double
    ): Double {
        val chordDx = x3 - x0
        val chordDy = y3 - y0
        if (chordDx == 0.0 && chordDy == 0.0) return -1.0
        var bestT = 0.0
        var bestOff = 0.0
        var t = 0.0
        while (t <= 1.0) {
            val px = cubicBezier(t, x0, x1, x2, x3)
            val py = cubicBezier(t, y0, y1, y2, y3)
            val off = abs((px - x0) * (-chordDy) + (py - y0) * chordDx)
            if (off > bestOff) {
                bestOff = off
                bestT = t
            }
            t += 1.0 / 64
        }
        return bestT
    }

    private fun captureMidShot(displayId: Int): String? = runCatching {
        readScreenshotPfd(captureScreen(displayId))
    }.getOrNull()

    fun tap(x: Int, y: Int, displayId: Int) {
        val random = Random.Default
        val offsetX = x + random.nextInt(-2, 3)
        val offsetY = y + random.nextInt(-2, 3)
        downSync(offsetX, offsetY, displayId)
        val pressDuration = random.nextLong(50, 100)
        Thread.sleep(pressDuration)
        val releaseX = offsetX + random.nextInt(-1, 2)
        val releaseY = offsetY + random.nextInt(-1, 2)

        upSync(releaseX, releaseY, displayId)
    }

    fun longPress(x: Int, y: Int, displayId: Int, holdDurationMs: Long = 800L) {
        val random = Random.Default

        val offsetX = x + random.nextInt(-2, 3)
        val offsetY = y + random.nextInt(-2, 3)

        downSync(offsetX, offsetY, displayId)
        val startTime = System.currentTimeMillis()
        var curX = offsetX
        var curY = offsetY

        while (System.currentTimeMillis() - startTime < holdDurationMs) {
            val interval = random.nextLong(80, 121)
            Thread.sleep(interval)
            if (random.nextFloat() > 0.4f) {
                curX += random.nextInt(-1, 2)
                curY += random.nextInt(-1, 2)
                curX = curX.coerceIn(x - 4, x + 4)
                curY = curY.coerceIn(y - 4, y + 4)
                moveSync(curX, curY, displayId)
            }
        }
        upSync(curX, curY, displayId)
    }

    fun cubicBezier(t: Double, p0: Double, p1: Double, p2: Double, p3: Double): Double {
        val mt = 1.0 - t
        return mt * mt * mt * p0 + 3 * mt * mt * t * p1 + 3 * mt * t * t * p2 + t * t * t * p3
    }

    private fun easeFastOutSlowIn(t: Double, peakTime: Double, decelPower: Double): Double {
        if (t <= 0.0) return 0.0
        if (t >= 1.0) return 1.0
        val s0 = (decelPower * peakTime) / (2.0 + (decelPower - 2.0) * peakTime)
        return if (t <= peakTime) {
            val u = t / peakTime
            s0 * u * u
        } else {
            val u = (1.0 - t) / (1.0 - peakTime)
            1.0 - (1.0 - s0) * u.pow(decelPower)
        }
    }

    fun moveAppToDisplay(packageName: String, displayId: Int) {
        client?.moveAppToDisplay(packageName, displayId)
    }

    fun setSize(width: Int, height: Int) {
        client?.setSize(width, height)
    }

    fun captureScreen(displayId: Int): ParcelFileDescriptor? {
        val [w, h] = if (displayId > 0 && DisplayMetricsStore.vdWidth > 0 && DisplayMetricsStore.vdHeight > 0) {
            DisplayMetricsStore.vdWidth to DisplayMetricsStore.vdHeight
        } else {
            DisplayMetricsStore.currentWidth to DisplayMetricsStore.currentHeight
        }
        setSize(w, h)
        return client?.captureScreen(displayId)
    }

    fun getClient(): InputControlClient? {
        var c = client
        if (c == null || !c.isAlive) {
            c = InputControlClient.connect(retries = 1, delayMs = 0)
            if (c != null) client = c
        }
        return c
    }

    fun getUidRxBytes(uid: Int): Long = getClient()?.getUidRxBytes(uid) ?: 0L
}