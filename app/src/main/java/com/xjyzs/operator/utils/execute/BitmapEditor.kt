package com.xjyzs.operator.utils.execute

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

object BitmapEditor {

    private const val INNER_COLOR = 0xFFFF007F.toInt()
    private const val OUTER_COLOR = 0xFFFFFFFF.toInt()
    private const val MIN_MARK_RATIO = 0.015f

    fun drawTapCrosshair(canvas: Canvas, cx: Float, cy: Float, pxPerDp: Float, shortSide: Int = 0) {
        val minRadius = shortSide * MIN_MARK_RATIO
        val radius = (7.5f * pxPerDp).coerceIn(12f, 16f).coerceAtLeast(minRadius)
        val tickLen = radius * 0.7f
        val innerStroke = (1.3f * pxPerDp).coerceIn(2.2f, 3.0f).coerceAtLeast(minRadius * 0.18f)
        val outerStroke = innerStroke + (1.3f * pxPerDp).coerceIn(2.2f, 2.8f)

        val path = Path().apply {
            addCircle(cx, cy, radius, Path.Direction.CW)
            moveTo(cx, cy - radius)
            lineTo(cx, cy - radius - tickLen)
            moveTo(cx, cy + radius)
            lineTo(cx, cy + radius + tickLen)
            moveTo(cx - radius, cy)
            lineTo(cx - radius - tickLen, cy)
            moveTo(cx + radius, cy)
            lineTo(cx + radius + tickLen, cy)
        }

        drawDualStrokePath(canvas, path, outerStroke, innerStroke)
    }

    fun drawSwipeArrow(
        canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, pxPerDp: Float,
        shortSide: Int = 0
    ) {
        val minRadius = shortSide * MIN_MARK_RATIO
        val baseRadius = (7.5f * pxPerDp).coerceIn(12f, 16f).coerceAtLeast(minRadius)
        val startRadius = baseRadius * 0.55f
        val headLen = baseRadius * 1.0f
        val innerStroke = (1.3f * pxPerDp).coerceIn(2.2f, 3.0f).coerceAtLeast(minRadius * 0.18f)
        val outerStroke = innerStroke + (1.3f * pxPerDp).coerceIn(2.2f, 2.8f)

        val dx = x2 - x1
        val dy = y2 - y1
        val dist = hypot(dx, dy)

        val path = Path().apply {
            addCircle(x1, y1, startRadius, Path.Direction.CW)

            if (dist > startRadius * 1.2f) {
                val angle = atan2(dy.toDouble(), dx.toDouble())
                val lineStartX = x1 + (startRadius * cos(angle)).toFloat()
                val lineStartY = y1 + (startRadius * sin(angle)).toFloat()

                moveTo(lineStartX, lineStartY)
                lineTo(x2, y2)

                val wingAngle = PI / 6.0
                val leftX = x2 - (headLen * cos(angle - wingAngle)).toFloat()
                val leftY = y2 - (headLen * sin(angle - wingAngle)).toFloat()
                val rightX = x2 - (headLen * cos(angle + wingAngle)).toFloat()
                val rightY = y2 - (headLen * sin(angle + wingAngle)).toFloat()

                moveTo(leftX, leftY)
                lineTo(x2, y2)
                lineTo(rightX, rightY)
            }
        }

        drawDualStrokePath(canvas, path, outerStroke, innerStroke)
    }

    private fun drawDualStrokePath(
        canvas: Canvas, path: Path, outerStroke: Float, innerStroke: Float
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        paint.color = OUTER_COLOR
        paint.strokeWidth = outerStroke
        canvas.drawPath(path, paint)

        paint.color = INNER_COLOR
        paint.strokeWidth = innerStroke
        canvas.drawPath(path, paint)
    }

    private const val RULER_COLOR = 0xE600E5FF.toInt()
    private const val RULER_BG_COLOR = 0xB3000000.toInt()
    private const val GRID_DARK_COLOR = 0x3D000000
    private const val GRID_LIGHT_COLOR = 0x4D00E5FF

    fun drawRuler(canvas: Canvas, width: Int, height: Int, pxPerDp: Float) {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val kWidth = w / 999f
        val kHeight = h / 999f
        val shortSide = min(w, h)

        // 尺寸下限按图片短边比例计算，大图（平板）等比放大；下限在常见手机短边 1080 时不超过原值，手机观感不变
        val minGridStroke = shortSide * 0.0016f
        val minDashLen = shortSide * 0.01f
        val minMajorTick = shortSide * 0.016f
        val minMinorTick = shortSide * 0.008f
        val minTickInner = shortSide * 0.0018f
        val minTickOuterExtra = shortSide * 0.0015f
        val minTextSize = shortSide * 0.018f
        val minPadX = shortSide * 0.005f
        val minPadY = shortSide * 0.0025f
        val minPillRadius = shortSide * 0.005f
        val minTopTextGap = shortSide * 0.003f
        val minLeftTextGap = shortSide * 0.005f

        val gridStroke = (0.9f * pxPerDp).coerceIn(1f, 2.2f).coerceAtLeast(minGridStroke)
        val dashLen = (6f * pxPerDp).coerceIn(6f, 16f).coerceAtLeast(minDashLen)
        val dashEffect = DashPathEffect(floatArrayOf(dashLen, dashLen), 0f)

        val gridDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = GRID_DARK_COLOR
            strokeWidth = gridStroke + 1f
            pathEffect = dashEffect
        }
        val gridLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = GRID_LIGHT_COLOR
            strokeWidth = gridStroke
            pathEffect = dashEffect
        }

        val gridPath = Path()
        for (coord in 100..900 step 100) {
            val x = coord * kWidth
            gridPath.moveTo(x, 0f)
            gridPath.lineTo(x, h)
            val y = coord * kHeight
            gridPath.moveTo(0f, y)
            gridPath.lineTo(w, y)
        }
        canvas.drawPath(gridPath, gridDarkPaint)
        canvas.drawPath(gridPath, gridLightPaint)

        val majorTickLen = (10f * pxPerDp).coerceIn(14f, 28f).coerceAtLeast(minMajorTick)
        val minorTickLen = (5f * pxPerDp).coerceIn(7f, 14f).coerceAtLeast(minMinorTick)
        val tickInnerStroke = (1.1f * pxPerDp).coerceIn(1.5f, 3f).coerceAtLeast(minTickInner)
        val tickOuterStroke = tickInnerStroke +
            (1.0f * pxPerDp).coerceIn(1.5f, 2.5f).coerceAtLeast(minTickOuterExtra)

        val tickPath = Path()
        for (coord in 50..950 step 50) {
            val isMajor = coord % 100 == 0
            val len = if (isMajor) majorTickLen else minorTickLen
            val x = coord * kWidth
            tickPath.moveTo(x, 0f)
            tickPath.lineTo(x, len)
            tickPath.moveTo(x, h)
            tickPath.lineTo(x, h - len)

            val y = coord * kHeight
            tickPath.moveTo(0f, y)
            tickPath.lineTo(len, y)
            tickPath.moveTo(w, y)
            tickPath.lineTo(w - len, y)
        }

        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        tickPaint.color = RULER_BG_COLOR
        tickPaint.strokeWidth = tickOuterStroke
        canvas.drawPath(tickPath, tickPaint)
        tickPaint.color = RULER_COLOR
        tickPaint.strokeWidth = tickInnerStroke
        canvas.drawPath(tickPath, tickPaint)

        val textSize = (10f * pxPerDp).coerceIn(18f, 32f).coerceAtLeast(minTextSize)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = RULER_COLOR
            this.textSize = textSize
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = RULER_BG_COLOR
        }
        val padX = (3f * pxPerDp).coerceIn(4f, 8f).coerceAtLeast(minPadX)
        val padY = (1.5f * pxPerDp).coerceIn(2f, 5f).coerceAtLeast(minPadY)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pillRadius = (3f * pxPerDp).coerceIn(3f, 7f).coerceAtLeast(minPillRadius)

        // 顶部 X 轴刻度文字 (100..900)
        textPaint.textAlign = Paint.Align.CENTER
        val topTextTop = majorTickLen +
            (2f * pxPerDp).coerceIn(2f, 6f).coerceAtLeast(minTopTextGap)
        val topBaseline = topTextTop - fm.ascent
        for (coord in 100..900 step 100) {
            val label = coord.toString()
            val cx = coord * kWidth
            val tw = textPaint.measureText(label)
            val rect = RectF(
                cx - tw / 2f - padX,
                topTextTop - padY,
                cx + tw / 2f + padX,
                topTextTop + textHeight + padY
            )
            canvas.drawRoundRect(rect, pillRadius, pillRadius, pillPaint)
            canvas.drawText(label, cx, topBaseline, textPaint)
        }

        // 左侧 Y 轴刻度文字 (100..900)
        textPaint.textAlign = Paint.Align.LEFT
        val leftTextX = majorTickLen +
            (3f * pxPerDp).coerceIn(3f, 8f).coerceAtLeast(minLeftTextGap)
        for (coord in 100..900 step 100) {
            val label = coord.toString()
            val cy = coord * kHeight
            val tw = textPaint.measureText(label)
            val rectTop = cy - textHeight / 2f - padY
            val rectBottom = cy + textHeight / 2f + padY
            val rect = RectF(
                leftTextX - padX, rectTop, leftTextX + tw + padX, rectBottom
            )
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawRoundRect(rect, pillRadius, pillRadius, pillPaint)
            canvas.drawText(label, leftTextX, baseline, textPaint)
        }
    }
}