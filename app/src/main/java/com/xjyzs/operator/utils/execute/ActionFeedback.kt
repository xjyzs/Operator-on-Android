package com.xjyzs.operator.utils.execute

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.core.graphics.scale
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ImageMarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

internal class Thumb(val w: Int, val h: Int, val rgb: IntArray) {
    val g: IntArray by lazy(LazyThreadSafetyMode.NONE) {
        IntArray(rgb.size) {
            val c = rgb[it]
            (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 151 + (c and 255) * 28) shr 8
        }
    }
}

private class Region(val cnt: Int, val box: IntArray) // box: l,t,r,b，0-999

private class FrameDiff(
    val changed: Int, // 有效变化块数
    val total: Int, val regions: List<Region> // 按块数降序
)

private class BlockMask(val bw: Int, val bh: Int, val m: BooleanArray)

private class DeadSwipe(val dir: String, val x: Float, val y: Float)

private class SwipeGeom(
    val vertical: Boolean,
    val dir: String,
    val axisLen: Int,
    val expectedPx: Int,
    val expectedPct: Float,
    val expectedSign: Int
) {
    fun movedPct(shiftPx: Int): Float = shiftPx * 100f / axisLen

    fun ratio(shiftPx: Int): Float = movedPct(shiftPx) / expectedPct
}

private const val THUMB_PX_PER_DP = 0.4f
private const val THUMB_MIN_W = 64
private const val THUMB_MAX_W = 640
private const val BLK = 4 // 4x4 缩略图像素为一块
private const val PIX_THR = 20 // RGB 单通道差阈值
private const val BLK_MIN = 3 // 一块里至少 3 个像素变化才算该块变化
private const val NOISE_BLOCKS = 2   // 固定块数噪声阈值
private const val TAP_REPEAT = 40 // 判定 tap / 滑动起点是否属于同一区域的距离

private const val MERGE_GAP = 1 // 相距 <=1 块的变化合并为同一区域
private const val MAX_REPORT_REGIONS = 3
private const val TINY_SIDE_DP = 24f       // 微小变化阈值：相当于 24x24dp 区域的物理边长
private const val TINY_BLOCKS_FALLBACK = 12 // 屏幕信息不可用时的兜底块数
private const val EXTRA_SHOT_DELAY_MS = 500L // 补截图前的等待时间

internal fun calcThumbWidth(origW: Int, dpi: Int): Int {
    val screenshotPxPerDp = DisplayMetricsStore.screenshotPxPerDp(dpi)
    val widthDp = origW / screenshotPxPerDp
    val minW = minOf(THUMB_MIN_W, origW)
    val maxW = minOf(THUMB_MAX_W, origW)
    return (widthDp * THUMB_PX_PER_DP).roundToInt().coerceIn(minW, maxW)
}

private fun tinyBlockCount(thumbW: Int): Int {
    val dpi = DisplayMetricsStore.densityDpi.takeIf { it > 0 } ?: 480
    val screenW = DisplayMetricsStore.width
    if (screenW <= 0 || thumbW <= 0) return TINY_BLOCKS_FALLBACK
    val pxPerDp = thumbW * dpi.toFloat() / (160f * screenW) // 缩略图每 dp 像素数
    val side = TINY_SIDE_DP * pxPerDp / BLK // 阈值边长换算成块
    return (side * side).roundToInt().coerceIn(6, 48)
}

object ActionFeedback {
    private val deadTaps = ArrayList<ImageMarker.Tap>()
    private val deadDirs = ArrayList<DeadSwipe>()
    private var prevThumb: Thumb? = null
    private var swipeMidShot: String? = null

    private val ALL_SWIPE_DIRS = listOf("up", "down", "left", "right")

    /** 新任务/切换或清空会话时调用 */
    fun reset() {
        deadTaps.clear(); deadDirs.clear(); prevThumb = null; swipeMidShot = null
    }

    /** 记录弧形滑动过程中（垂直偏移量最大处）截取的中间截图 */
    internal fun noteSwipeMidShot(dataUrl: String?) {
        swipeMidShot = dataUrl
    }

    internal fun hasVisualChange(before: Thumb?, afterDataUrl: String?): Boolean {
        if (before == null) return true
        val after = decodeThumb(afterDataUrl) ?: return false
        val bm = blockMask(before, after) ?: return true
        return summarize(bm, before.w, before.h).changed > 0
    }

    /**
     * @param retake 微小变化时的补截图函数
     */
    suspend fun analyze(
        curDataUrl: String?, marker: ImageMarker?, retake: (suspend () -> String?)? = null
    ): String = withContext(Dispatchers.Default) {
        val midShot = swipeMidShot
        swipeMidShot = null
        if (curDataUrl == null) {
            prevThumb = null
            return@withContext ""
        }
        val cur = decodeThumb(curDataUrl)
        val p = prevThumb
        prevThumb = cur
        if (p == null || cur == null || marker == null) return@withContext ""

        // 点击且变化微小时，等待后补截一张，两张 after 一致说明是真实变化
        var stable: Boolean? = null
        if (retake != null && marker is ImageMarker.Tap) {
            val bm = blockMask(p, cur)
            if (bm != null) {
                val d = summarize(bm, p.w, p.h)
                if (d.changed in 1..tinyBlockCount(cur.w)) {
                    delay(EXTRA_SHOT_DELAY_MS.milliseconds)
                    val extra = retake()?.let { decodeThumb(it) }
                    val bm2 = extra?.let { blockMask(cur, it) }
                    if (bm2 != null) stable = summarize(bm2, cur.w, cur.h).changed == 0
                }
            }
        }
        analyzeThumbs(p, cur, marker, stable, midShot)
    }

    internal fun analyzeThumbs(
        p: Thumb, cur: Thumb, marker: ImageMarker, stable: Boolean? = null, midShot: String? = null
    ): String {
        val bm = blockMask(p, cur) ?: return "" // 分辨率 / 方向变化
        val d = summarize(bm, p.w, p.h)

        val dead = d.changed == 0
        val pct = d.changed * 100f / d.total

        return when (marker) {
            is ImageMarker.Tap -> tapFeedback(marker, dead, pct, d, tinyBlockCount(p.w), stable)
            is ImageMarker.Swipe -> swipeFeedback(p, cur, marker, dead, midShot)
        }
    }

    private fun tapFeedback(
        t: ImageMarker.Tap, dead: Boolean, pct: Float, d: FrameDiff, tiny: Int, stable: Boolean?
    ): String {
        val x = t.x.roundToInt()
        val y = t.y.roundToInt()
        if (dead) {
            deadTaps.add(t)
            val attempts = deadTaps.count { near(it, t) }
            return if (attempts >= 2) {
                "No visual change after tapping ($x, $y) ($attempts consecutive attempts here). This element is likely non-interactive or already active—try another control or action.\n"
            } else {
                "No visual change after tapping ($x, $y). Verify crosshair alignment, wait if loading, or try a different element.\n"
            }
        }

        val where = d.regions.take(MAX_REPORT_REGIONS)
            .joinToString(", ") { "[${it.box[0]}, ${it.box[1]}, ${it.box[2]}, ${it.box[3]}]" }
        val more =
            if (d.regions.size > MAX_REPORT_REGIONS) " (+${d.regions.size - MAX_REPORT_REGIONS} more)" else ""

        if (d.changed <= tiny) {
            if (stable == true) {
                // 变化在 500ms 内保持不动，是真实变化，而非动画/光标闪烁
                deadTaps.clear()
                deadDirs.clear()
                return String.format(
                    Locale.US, "Subtle screen change (%.1f%%) at %s%s\n", pct, where, more
                )
            }
            deadTaps.add(t)
            val attempts = deadTaps.count { near(it, t) }
            val rep = if (attempts >= 2) " ($attempts consecutive attempts here)" else ""
            return String.format(
                Locale.US,
                "Only a tiny region changed (%.2f%%) at %s%s after tapping ($x, $y)%s\n",
                pct,
                where,
                more,
                rep
            )
        }

        deadTaps.clear()
        deadDirs.clear()
        if (pct > 10f) return ""
        return String.format(
            Locale.US, "Subtle screen change (%.1f%%) at %s%s\n", pct, where, more
        )
    }

    private fun swipeFeedback(
        a: Thumb, b: Thumb, s: ImageMarker.Swipe, dead: Boolean, midShot: String? = null
    ): String {
        val geom = swipeGeom(a, s) ?: return "" // 滑动过短或期望位移无效
        if (dead) {
            val motionAxis = midShotDetectedAxis(a, midShot, s, geom.vertical, geom.expectedPx)
            markDeadDir(geom.dir, s.x1, s.y1)
            val untried = untriedDirs(s.x1, s.y1)
            val triedSuffix = if (untried.isNotEmpty()) {
                " (untried: ${untried.joinToString(", ")})"
            } else {
                " (all 4 directions tried)"
            }
            return when (motionAxis) {
                null -> "No screen change after swiping ${geom.dir}$triedSuffix. " + "Ensure the gesture starts inside a scrollable container or try another direction\n"

                geom.vertical -> {
                    // 主轴有移动但松手后回弹归位：overscroll 回弹，已到该方向的滚动边界
                    val tail = if (untried.isEmpty()) {
                        ". The area around (${s.x1.roundToInt()}, ${s.y1.roundToInt()}) may not be scrollable\n"
                    } else {
                        ". Try another direction\n"
                    }
                    "No screen change after swiping ${geom.dir}—content moved during the gesture but snapped back, likely reached the scroll boundary$triedSuffix$tail"
                }

                else -> "No screen change after swiping ${geom.dir}. The container supports ${if (geom.vertical) "horizontal" else "vertical"} swipe\n"
            }
        }

        val shift = abs(estimateShift(a, b, geom.vertical, geom.expectedPx, geom.expectedSign))
        if (shift == 0) {
            deadTaps.clear()
            deadDirs.clear()
            return ""
        }

        val movedPct = geom.movedPct(shift)
        val ratio = geom.ratio(shift)

        return when {
            // 一般滚动
            ratio in 0.8f..1.15f -> {
                deadDirs.clear()
                deadTaps.clear()
                ""
            }
            // 快速滚动
            ratio > 1.15f -> {
                deadDirs.clear()
                deadTaps.clear()
                String.format(
                    Locale.US,
                    "Content scrolled %.0f%% (exceeded %.0f%% drag due to fling inertia)\n",
                    movedPct,
                    geom.expectedPct
                )
            }
            // 只滚动一部分
            ratio >= 0.2f -> {
                deadDirs.clear()
                deadTaps.clear()
                String.format(
                    Locale.US,
                    "Content scrolled %.0f%% (of %.0f%% drag)\n",
                    movedPct,
                    geom.expectedPct
                )
            }
            // 到边界
            else -> {
                markDeadDir(geom.dir, s.x1, s.y1)
                String.format(
                    Locale.US,
                    "Content barely moved (%.0f%% of %.0f%% drag) after swiping %s—likely reached the scroll boundary\n",
                    movedPct,
                    geom.expectedPct,
                    geom.dir
                )
            }
        }
    }

    private fun swipeGeom(before: Thumb, s: ImageMarker.Swipe): SwipeGeom? {
        val dx = s.x2 - s.x1
        val dy = s.y2 - s.y1
        val vertical = abs(dy) >= abs(dx)
        val dir =
            if (vertical) (if (dy < 0) "up" else "down") else (if (dx < 0) "left" else "right")
        val axisLen = if (vertical) before.h else before.w
        val dist = if (vertical) abs(dy) else abs(dx)
        val expectedPx = (dist * axisLen / 999f).roundToInt()
        val expectedPct = dist / 9.99f
        if (expectedPct < 1f || expectedPx <= 0) return null
        val expectedSign = if (vertical) (if (dy < 0) -1 else 1) else (if (dx < 0) -1 else 1)
        return SwipeGeom(vertical, dir, axisLen, expectedPx, expectedPct, expectedSign)
    }

    private fun midShotDetectedAxis(
        before: Thumb, midShot: String?, s: ImageMarker.Swipe, vertical: Boolean, expectedPx: Int
    ): Boolean? {
        val mid = midShot?.let { decodeThumb(midShot) } ?: return null
        val bm = blockMask(before, mid) ?: return null // 已含宽高一致性校验
        if (summarize(bm, before.w, before.h).changed == 0) return null
        val dx = s.x2 - s.x1
        val dy = s.y2 - s.y1
        val parallelSign = if (vertical) (if (dy < 0) -1 else 1) else (if (dx < 0) -1 else 1)
        val parallelExpected = expectedPx / 2 // 中点处平行轴只滑了约全程一半
        val perpAxisLen = if (vertical) before.w else before.h
        val perpExpected =
            (expectedPx / 4).coerceAtMost(perpAxisLen / 6).coerceAtLeast(3) // 法向只是略微偏移
        val vShift = estimateShift(
            before,
            mid,
            true,
            if (vertical) parallelExpected else perpExpected,
            if (vertical) parallelSign else 0
        )
        val hShift = estimateShift(
            before,
            mid,
            false,
            if (vertical) perpExpected else parallelExpected,
            if (vertical) 0 else parallelSign
        )
        if (vShift == 0 && hShift == 0) return null // 水波纹、光标闪烁等非平移变化
        return when {
            hShift != 0 && vShift == 0 -> false
            hShift == 0 -> true
            else -> abs(vShift) >= abs(hShift)
        }
    }

    internal fun swipeMoveRatio(
        beforeDataUrl: String?, afterDataUrl: String?, swipe: ImageMarker.Swipe
    ): Float? {
        val before = decodeThumb(beforeDataUrl) ?: return null
        val after = decodeThumb(afterDataUrl) ?: return null
        if (before.w != after.w || before.h != after.h) return null
        val geom = swipeGeom(before, swipe) ?: return null
        val shift =
            abs(estimateShift(before, after, geom.vertical, geom.expectedPx, geom.expectedSign))
        return geom.ratio(shift)
    }

    private fun near(a: ImageMarker.Tap, b: ImageMarker.Tap) =
        abs(a.x - b.x) <= TAP_REPEAT && abs(a.y - b.y) <= TAP_REPEAT

    private fun markDeadDir(dir: String, x: Float, y: Float) {
        val same = deadDirs.any { it.dir == dir && nearOrigin(it, x, y) }
        if (!same) deadDirs.add(DeadSwipe(dir, x, y))
    }

    private fun untriedDirs(x: Float, y: Float): List<String> =
        ALL_SWIPE_DIRS.filter { d -> deadDirs.none { it.dir == d && nearOrigin(it, x, y) } }

    private fun nearOrigin(d: DeadSwipe, x: Float, y: Float) =
        abs(d.x - x) <= TAP_REPEAT && abs(d.y - y) <= TAP_REPEAT


    internal fun decodeThumb(dataUrl: String?): Thumb? = try {
        if (dataUrl.isNullOrEmpty()) return null
        val bytes = Base64.decode(dataUrl.substringAfter("base64,"), Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val thumbW = calcThumbWidth(bounds.outWidth, DisplayMetricsStore.densityDpi)
        val sampleSize = Integer.highestOneBit((bounds.outWidth / thumbW).coerceAtLeast(1))
        val full = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })
            ?: return null
        val th = (thumbW.toLong() * full.height / full.width).toInt().coerceAtLeast(8)
        val s = full.scale(thumbW, th)
        val px = IntArray(thumbW * th)
        s.getPixels(px, 0, thumbW, 0, 0, thumbW, th)
        if (s !== full) s.recycle()
        full.recycle()
        Thumb(w = thumbW, h = th, rgb = px)
    } catch (_: Exception) {
        null
    }

    private fun blockMask(a: Thumb, b: Thumb): BlockMask? {
        if (a.w != b.w || a.h != b.h) return null
        val bw = a.w / BLK
        val bh = a.h / BLK
        if (bw == 0 || bh == 0) return null
        val m = BooleanArray(bw * bh)
        for (by in 0 until bh) for (bx in 0 until bw) {
            var c = 0
            for (y in 0 until BLK) for (x in 0 until BLK) {
                val i = (by * BLK + y) * a.w + bx * BLK + x
                val p1 = a.rgb[i]
                val p2 = b.rgb[i]
                if (p1 == p2) continue
                val dr = abs(((p1 ushr 16) and 0xFF) - ((p2 ushr 16) and 0xFF))
                val dg = abs(((p1 ushr 8) and 0xFF) - ((p2 ushr 8) and 0xFF))
                val db = abs((p1 and 0xFF) - (p2 and 0xFF))
                if (dr > PIX_THR || dg > PIX_THR || db > PIX_THR) c++
            }
            if (c >= BLK_MIN) m[by * bw + bx] = true
        }
        return BlockMask(bw, bh, m)
    }

    private fun summarize(bm: BlockMask, w: Int, h: Int): FrameDiff {
        val bw = bm.bw
        val bh = bm.bh
        val m = bm.m

        val dil = BooleanArray(m.size)
        for (i in m.indices) {
            if (!m[i]) continue
            val cx = i % bw;
            val cy = i / bw
            for (dy in -MERGE_GAP..MERGE_GAP) for (dx in -MERGE_GAP..MERGE_GAP) {
                val nx = cx + dx;
                val ny = cy + dy
                if (nx in 0 until bw && ny in 0 until bh) dil[ny * bw + nx] = true
            }
        }

        val visited = BooleanArray(m.size)
        val stack = IntArray(m.size)
        val regions = ArrayList<Region>()
        var changed = 0
        for (start in m.indices) {
            if (!m[start] || visited[start]) continue
            var sp = 0
            stack[sp++] = start
            visited[start] = true
            var cnt = 0
            var l = Int.MAX_VALUE;
            var t = Int.MAX_VALUE;
            var r = -1;
            var bt = -1
            while (sp > 0) {
                val cur = stack[--sp]
                val cx = cur % bw;
                val cy = cur / bw
                if (m[cur]) { // 只统计真实变化块，膨胀块仅用于连通
                    cnt++
                    if (cx < l) l = cx; if (cx > r) r = cx
                    if (cy < t) t = cy; if (cy > bt) bt = cy
                }
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx;
                    val ny = cy + dy
                    if (nx !in 0 until bw || ny !in 0 until bh) continue
                    val ni = ny * bw + nx
                    if (dil[ni] && !visited[ni]) {
                        visited[ni] = true; stack[sp++] = ni
                    }
                }
            }
            if (cnt <= NOISE_BLOCKS) continue // 孤立的 1~2 块为像素级噪声

            var x1 = l * BLK * 999 / w
            var y1 = t * BLK * 999 / h
            val x2 = ((r + 1) * BLK * 999 / w).coerceAtMost(999)
            val y2 = ((bt + 1) * BLK * 999 / h).coerceAtMost(999)
            if (x1 >= x2) x1 = (x2 - 1).coerceAtLeast(0) // 保证宽高非 0
            if (y1 >= y2) y1 = (y2 - 1).coerceAtLeast(0)
            regions.add(Region(cnt, intArrayOf(x1, y1, x2, y2)))
            changed += cnt
        }
        regions.sortByDescending { it.cnt }
        return FrameDiff(changed, bh * bw, regions)
    }

    private fun estimateShift(
        a: Thumb, b: Thumb, vertical: Boolean, expected: Int, expectedSign: Int = 0
    ): Int {
        val w = a.w
        val h = a.h
        if (w < 6 || h < 8) return 0
        val len = if (vertical) h else w
        val maxD = minOf(expected * 3 / 2 + 2, (len * 3) / 4)
        if (maxD <= 0) return 0

        val y0 = (h * 0.05f).roundToInt().coerceIn(1, h - 3)
        val nPx = w * h

        val rawAct = BooleanArray(nPx)
        var rawCount = 0
        for (y in y0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val p1 = a.rgb[i]
                val p2 = b.rgb[i]
                if (p1 == p2) continue
                val dr = abs(((p1 ushr 16) and 0xFF) - ((p2 ushr 16) and 0xFF))
                val dg = abs(((p1 ushr 8) and 0xFF) - ((p2 ushr 8) and 0xFF))
                val db = abs((p1 and 0xFF) - (p2 and 0xFF))
                if (dr > 10 || dg > 10 || db > 10) {
                    rawAct[i] = true
                    rawCount++
                }
            }
        }
        if (rawCount == 0) return 0

        val actMask = BooleanArray(nPx)
        for (y in y0 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                if (rawAct[i] || rawAct[i - 1] || rawAct[i + 1] || rawAct[i - w] || rawAct[i + w]) {
                    actMask[i] = true
                }
            }
        }

        val [gxa, gya] = sobelGrad(a.g, w, h, y0)
        val [gxb, gyb] = sobelGrad(b.g, w, h, y0)

        val stage1 = estimateGlobalAb(
            a.g, b.g, w, h, y0, maxD, vertical, expectedSign, actMask, gxa, gya, gxb, gyb
        )
        if (stage1 != 0) return stage1

        return estimateGlobalDiffGrad(w, h, y0, maxD, vertical, actMask, gxa, gya, gxb, gyb)
    }

    private fun sobelGrad(g: IntArray, w: Int, h: Int, y0: Int): Pair<IntArray, IntArray> {
        val gx = IntArray(w * h)
        val gy = IntArray(w * h)
        val ys = y0.coerceAtLeast(1)
        val ye = h - 1
        for (y in ys until ye) {
            val r0 = (y - 1) * w
            val r1 = y * w
            val r2 = (y + 1) * w
            for (x in 1 until w - 1) {
                gx[r1 + x] =
                    (g[r0 + x + 1] + 2 * g[r1 + x + 1] + g[r2 + x + 1]) - (g[r0 + x - 1] + 2 * g[r1 + x - 1] + g[r2 + x - 1])
                gy[r1 + x] =
                    (g[r2 + x - 1] + 2 * g[r2 + x] + g[r2 + x + 1]) - (g[r0 + x - 1] + 2 * g[r0 + x] + g[r0 + x + 1])
            }
        }
        return gx to gy
    }

    private fun evalGlobalAb(
        w: Int,
        h: Int,
        y0: Int,
        d: Int,
        vertical: Boolean,
        actMask: BooleanArray,
        gxa: IntArray,
        gya: IntArray,
        gxb: IntArray,
        gyb: IntArray,
        minEnergySum: Double,
        minEdgePixels: Int
    ): Double {
        var dot = 0.0
        var ea = 0.0
        var eb = 0.0
        var edgeCnt = 0
        val yEnd = h - 1
        val xEnd = w - 1

        val ys = if (vertical) maxOf(y0, y0 - d) else y0
        val ye = if (vertical) minOf(yEnd, yEnd - d) else yEnd
        val xs = if (vertical) 1 else maxOf(1, 1 - d)
        val xe = if (vertical) xEnd else minOf(xEnd, xEnd - d)
        if (ys >= ye || xs >= xe) return -1.0

        for (y in ys until ye) {
            val yb = if (vertical) y + d else y
            val ra = y * w
            val rb = yb * w
            for (x in xs until xe) {
                val ia = ra + x
                if (!actMask[ia]) continue
                val xb = if (vertical) x else x + d
                val ib = rb + xb
                if (!actMask[ib]) continue

                val ux = gxa[ia]
                val uy = gya[ia]
                val vx = gxb[ib]
                val vy = gyb[ib]
                if ((ux or uy or vx or vy) == 0) continue

                dot += ux.toDouble() * vx + uy.toDouble() * vy
                ea += ux.toDouble() * ux + uy.toDouble() * uy
                eb += vx.toDouble() * vx + vy.toDouble() * vy
                if (abs(ux) + abs(uy) > 16 || abs(vx) + abs(vy) > 16) edgeCnt++
            }
        }
        if (ea + eb < minEnergySum || edgeCnt < minEdgePixels) return -1.0
        return (2.0 * dot) / (ea + eb)
    }

    private fun estimateGlobalAb(
        ga: IntArray,
        gb: IntArray,
        w: Int,
        h: Int,
        y0: Int,
        maxD: Int,
        vertical: Boolean,
        expectedSign: Int,
        actMask: BooleanArray,
        gxa: IntArray,
        gya: IntArray,
        gxb: IntArray,
        gyb: IntArray
    ): Int {
        var totalEA = 0.0
        var totalEB = 0.0
        for (y in y0 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                if (!actMask[i]) continue
                totalEA += gxa[i].toDouble() * gxa[i] + gya[i].toDouble() * gya[i]
                totalEB += gxb[i].toDouble() * gxb[i] + gyb[i].toDouble() * gyb[i]
            }
        }
        val totalRef = 0.5 * (totalEA + totalEB)
        if (totalRef <= 0.0) return 0

        val minEnergySum = totalRef * 0.14 // 至少 7% 活动边缘能量参与重叠匹配
        val minEdgePixels = 20

        val s0 = evalGlobalAb(
            w, h, y0, 0, vertical, actMask, gxa, gya, gxb, gyb, minEnergySum * 0.25, 8
        ).coerceAtLeast(0.0)

        // 小图全搜；大图2x2均值降采样粗搜出峰，再全分辨率精搜
        val candidates = ArrayList<Int>()
        if (w * h <= 80_000) {
            for (d in -maxD..maxD) if (d != 0) candidates.add(d)
        } else {
            val w2 = w / 2
            val h2 = h / 2
            val y02 = (y0 / 2).coerceIn(1, h2 - 3)
            val maxD2 = (maxD / 2 + 1).coerceAtMost((if (vertical) h2 else w2) * 3 / 4)
            val g2a = IntArray(w2 * h2)
            val g2b = IntArray(w2 * h2)
            val act2 = BooleanArray(w2 * h2)

            for (y2 in 0 until h2) {
                val y = y2 * 2
                val r0 = y * w
                val r1 = (y + 1) * w
                val r2 = y2 * w2
                for (x2 in 0 until w2) {
                    val x = x2 * 2
                    val i0 = r0 + x
                    val i1 = r1 + x
                    val idx2 = r2 + x2
                    g2a[idx2] = (ga[i0] + ga[i0 + 1] + ga[i1] + ga[i1 + 1]) shr 2
                    g2b[idx2] = (gb[i0] + gb[i0 + 1] + gb[i1] + gb[i1 + 1]) shr 2
                    act2[idx2] = actMask[i0] || actMask[i0 + 1] || actMask[i1] || actMask[i1 + 1]
                }
            }

            val [gx2a, gy2a] = sobelGrad(g2a, w2, h2, y02)
            val [gx2b, gy2b] = sobelGrad(g2b, w2, h2, y02)
            var ref2A = 0.0
            var ref2B = 0.0
            for (y2 in y02 until h2 - 1) {
                val r2 = y2 * w2
                for (x2 in 1 until w2 - 1) {
                    val i2 = r2 + x2
                    if (!act2[i2]) continue
                    ref2A += gx2a[i2].toDouble() * gx2a[i2] + gy2a[i2].toDouble() * gy2a[i2]
                    ref2B += gx2b[i2].toDouble() * gx2b[i2] + gy2b[i2].toDouble() * gy2b[i2]
                }
            }
            val minE2 = 0.5 * (ref2A + ref2B) * 0.14
            val scores2 = DoubleArray(2 * maxD2 + 1) { -1.0 }
            for (d2 in -maxD2..maxD2) {
                if (d2 == 0) continue
                scores2[d2 + maxD2] = evalGlobalAb(
                    w2, h2, y02, d2, vertical, act2, gx2a, gy2a, gx2b, gy2b, minE2, 10
                )
            }

            // 选出前 4 个互相间隔 >= 3 的粗峰，以及小位移 [-6..6]
            val peaks = ArrayList<Int>()
            repeat(4) {
                var pD = 0
                var pS = 0.12
                for (d2 in -maxD2..maxD2) {
                    if (d2 == 0) continue
                    if (peaks.any { abs(it - d2) < 3 }) continue
                    val s = scores2[d2 + maxD2]
                    if (s > pS) {
                        pS = s
                        pD = d2
                    }
                }
                if (pD != 0) peaks.add(pD)
            }

            val added = BooleanArray(2 * maxD + 1)
            fun addCand(d: Int) {
                if (d != 0 && d in -maxD..maxD && !added[d + maxD]) {
                    added[d + maxD] = true
                    candidates.add(d)
                }
            }
            for (d in -6..6) addCand(d)
            for (p in peaks) {
                val base = p * 2
                for (k in -3..3) addCand(base + k)
            }
        }

        var bestD = 0
        var bestSim = -1.0
        for (d in candidates) {
            val s = evalGlobalAb(
                w, h, y0, d, vertical, actMask, gxa, gya, gxb, gyb, minEnergySum, minEdgePixels
            )
            val better = if (expectedSign != 0 && abs(s - bestSim) < 0.03) {
                (d * expectedSign > 0) && bestD * expectedSign <= 0
            } else {
                s > bestSim
            }
            if (better) {
                bestSim = s
                bestD = d
            }
        }

        if (bestD != 0 && bestSim >= 0.42 && (1.0 - bestSim) < (1.0 - s0) * 0.65 && bestSim > s0 + 0.10) {
            return bestD
        }
        return 0
    }

    private fun estimateGlobalDiffGrad(
        w: Int,
        h: Int,
        y0: Int,
        maxD: Int,
        vertical: Boolean,
        actMask: BooleanArray,
        gxa: IntArray,
        gya: IntArray,
        gxb: IntArray,
        gyb: IntArray
    ): Int {
        val nPx = w * h
        val dx = IntArray(nPx)
        val dy = IntArray(nPx)
        val eDiff = DoubleArray(nPx)
        val step = if (nPx > 80_000) 2 else 1

        var sumE = 0.0
        var sumAbsE = 0.0
        var totalDiffEnergy = 0.0
        var maskCount = 0

        for (y in y0 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                if (!actMask[i]) continue
                maskCount++
                val ddx = gxb[i] - gxa[i]
                val ddy = gyb[i] - gya[i]
                dx[i] = ddx
                dy[i] = ddy
                totalDiffEnergy += ddx.toDouble() * ddx + ddy.toDouble() * ddy

                val ea = gxa[i].toDouble() * gxa[i] + gya[i].toDouble() * gya[i]
                val eb = gxb[i].toDouble() * gxb[i] + gyb[i].toDouble() * gyb[i]
                val ed = eb - ea
                eDiff[i] = ed
                sumE += ed
                sumAbsE += abs(ed)
            }
        }

        if (maskCount < 16 || totalDiffEnergy <= 0.0 || sumAbsE <= 0.0) return 0
        // 静态弹窗弹出/关闭会导致单边边缘能量剧增或剧减，直接拒绝
        if (abs(sumE) / sumAbsE > 0.75) return 0

        val minOverlapEnergy = totalDiffEnergy * 0.12
        var bestD = 0
        var bestSd = 0.0

        val yEnd = h - 1
        val xEnd = w - 1

        for (d in 1..maxD) {
            val ys = y0
            val ye = if (vertical) yEnd - d else yEnd
            val xs = 1
            val xLimit = if (vertical) xEnd else xEnd - d
            if (ys >= ye || xs >= xLimit) break

            var anti = 0.0
            var n1 = 0.0
            var n2 = 0.0
            var flip = 0.0
            var fe1 = 0.0
            var fe2 = 0.0
            var cnt = 0

            var y = ys
            while (y < ye) {
                val yb = if (vertical) y + d else y
                val r1 = y * w
                val r2 = yb * w
                var x = xs
                while (x < xLimit) {
                    val xb = if (vertical) x else x + d
                    val i1 = r1 + x
                    val i2 = r2 + xb
                    if (actMask[i1] && actMask[i2]) {
                        val dx1 = dx[i1].toDouble();
                        val dy1 = dy[i1].toDouble()
                        val dx2 = dx[i2].toDouble();
                        val dy2 = dy[i2].toDouble()
                        if (dx1 != 0.0 || dy1 != 0.0 || dx2 != 0.0 || dy2 != 0.0) {
                            anti -= dx1 * dx2 + dy1 * dy2
                            n1 += dx1 * dx1 + dy1 * dy1
                            n2 += dx2 * dx2 + dy2 * dy2

                            val ed1 = eDiff[i1]
                            val ed2 = eDiff[i2]
                            flip -= ed1 * ed2
                            fe1 += ed1 * ed1
                            fe2 += ed2 * ed2
                            cnt++
                        }
                    }
                    x += step
                }
                y += step
            }

            if (cnt >= 16 && (n1 + n2) * step * step >= minOverlapEnergy && n1 > 0.0 && n2 > 0.0) {
                val sd = anti / (0.5 * (n1 + n2))
                val fl = if (fe1 > 0.0 && fe2 > 0.0) flip / kotlin.math.sqrt(fe1 * fe2) else 0.0
                if (sd > bestSd && fl > 0.0) {
                    bestSd = sd
                    bestD = d
                }
            }
        }

        if (bestD == 0 || bestSd < 0.25) return 0
        return bestD
    }
}
