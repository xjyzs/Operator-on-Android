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
import kotlin.math.sin

object BitmapEditor {

    private const val INNER_COLOR = 0xE6FF007F.toInt()
    private const val OUTER_COLOR = 0xE6FFFFFF.toInt()

    fun drawTapReticle(canvas: Canvas, cx: Float, cy: Float, pxPerDp: Float) {
        val radius = (7.5f * pxPerDp).coerceIn(12f, 16f)
        val tickLen = radius * 0.45f
        val innerStroke = (1.3f * pxPerDp).coerceIn(2.2f, 3.0f)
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
        canvas: Canvas,
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        pxPerDp: Float
    ) {
        val baseRadius = (7.5f * pxPerDp).coerceIn(12f, 16f)
        val startRadius = baseRadius * 0.55f
        val headLen = baseRadius * 1.0f
        val innerStroke = (1.3f * pxPerDp).coerceIn(2.2f, 3.0f)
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
        canvas: Canvas,
        path: Path,
        outerStroke: Float,
        innerStroke: Float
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

        val gridStroke = (0.9f * pxPerDp).coerceIn(1f, 2.2f)
        val dashLen = (6f * pxPerDp).coerceIn(6f, 16f)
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

        val majorTickLen = (10f * pxPerDp).coerceIn(14f, 28f)
        val minorTickLen = (5f * pxPerDp).coerceIn(7f, 14f)
        val tickInnerStroke = (1.1f * pxPerDp).coerceIn(1.5f, 3f)
        val tickOuterStroke = tickInnerStroke + (1.0f * pxPerDp).coerceIn(1.5f, 2.5f)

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

        val textSize = (10f * pxPerDp).coerceIn(18f, 32f)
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
        val padX = (3f * pxPerDp).coerceIn(4f, 8f)
        val padY = (1.5f * pxPerDp).coerceIn(2f, 5f)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pillRadius = (3f * pxPerDp).coerceIn(3f, 7f)

        // 顶部 X 轴刻度文字 (100..900)
        textPaint.textAlign = Paint.Align.CENTER
        val topTextTop = majorTickLen + (2f * pxPerDp).coerceIn(2f, 6f)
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
        val leftTextX = majorTickLen + (3f * pxPerDp).coerceIn(3f, 8f)
        for (coord in 100..900 step 100) {
            val label = coord.toString()
            val cy = coord * kHeight
            val tw = textPaint.measureText(label)
            val rectTop = cy - textHeight / 2f - padY
            val rectBottom = cy + textHeight / 2f + padY
            val rect = RectF(
                leftTextX - padX,
                rectTop,
                leftTextX + tw + padX,
                rectBottom
            )
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawRoundRect(rect, pillRadius, pillRadius, pillPaint)
            canvas.drawText(label, leftTextX, baseline, textPaint)
        }
    }
}