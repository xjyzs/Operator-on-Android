package com.xjyzs.operator.utils.ui

import android.annotation.SuppressLint
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import kotlin.math.roundToInt

internal fun computeFittedSurfaceSize(
    maxWidth: Int,
    maxHeight: Int,
    contentWidth: Int,
    contentHeight: Int
): Pair<Int, Int> {
    val safeContentW = contentWidth.coerceAtLeast(1)
    val safeContentH = contentHeight.coerceAtLeast(1)
    val safeMaxW = maxWidth.coerceAtLeast(1)
    val safeMaxH = maxHeight.coerceAtLeast(1)
    val containerWider = safeMaxW.toLong() * safeContentH > safeMaxH.toLong() * safeContentW
    return if (containerWider) {
        val fittedW = ((safeMaxH.toLong() * safeContentW).toDouble() / safeContentH)
            .roundToInt()
            .coerceIn(1, safeMaxW)
        fittedW to safeMaxH
    } else {
        val fittedH = ((safeMaxW.toLong() * safeContentH).toDouble() / safeContentW)
            .roundToInt()
            .coerceIn(1, safeMaxH)
        safeMaxW to fittedH
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
fun VirtualDisplayViewer(
    modifier: Modifier = Modifier,
    width: Int,
    height: Int,
    densityDpi: Int = DisplayMetrics.DENSITY_DEFAULT,
    onDisplayReady: (displayId: Int) -> Unit = {}
) {
    val displayIdState = remember { mutableIntStateOf(-1) }
    val actualWidthState = remember(width) { mutableIntStateOf(width.coerceAtLeast(1)) }
    val actualHeightState = remember(height) { mutableIntStateOf(height.coerceAtLeast(1)) }

    val targetWidth = actualWidthState.intValue.coerceAtLeast(1)
    val targetHeight = actualHeightState.intValue.coerceAtLeast(1)

    Box(
        modifier = modifier.background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.layout { measurable, constraints ->
                val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else targetWidth
                val maxH = if (constraints.hasBoundedHeight) constraints.maxHeight else targetHeight
                val (fittedW, fittedH) = computeFittedSurfaceSize(
                    maxWidth = maxW,
                    maxHeight = maxH,
                    contentWidth = targetWidth,
                    contentHeight = targetHeight
                )
                val placeable = measurable.measure(Constraints.fixed(fittedW, fittedH))
                layout(fittedW, fittedH) {
                    placeable.placeRelative(0, 0)
                }
            },
            factory = { context ->
                SurfaceView(context).apply {
                    holder.setFixedSize(targetWidth, targetHeight)
                    tag = targetWidth to targetHeight

                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            val id = InputControlUtils.createVirtualDisplay(width, height, densityDpi)
                            displayIdState.intValue = id
                            val vdW = DisplayMetricsStore.vdWidth
                            val vdH = DisplayMetricsStore.vdHeight
                            if (id != -1 && vdW > 0 && vdH > 0 &&
                                (vdW != actualWidthState.intValue || vdH != actualHeightState.intValue)
                            ) {
                                actualWidthState.intValue = vdW
                                actualHeightState.intValue = vdH
                                holder.setFixedSize(vdW, vdH)
                                tag = vdW to vdH
                            }
                            InputControlUtils.attachSurfaceToVirtualDisplay(holder.surface)
                            if (id != -1) onDisplayReady(id)
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder, format: Int, w: Int, h: Int
                        ) {
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            InputControlUtils.detachSurfaceFromVirtualDisplay()
                        }
                    })

                    setOnTouchListener { v, event ->
                        val displayId = displayIdState.intValue
                        if (displayId == -1) return@setOnTouchListener false
                        val vdW = actualWidthState.intValue.coerceAtLeast(1)
                        val vdH = actualHeightState.intValue.coerceAtLeast(1)
                        val scaleX = vdW.toFloat() / v.width.coerceAtLeast(1)
                        val scaleY = vdH.toFloat() / v.height.coerceAtLeast(1)

                        fun mapX(raw: Float) = (raw * scaleX).toInt().coerceIn(0, vdW - 1)
                        fun mapY(raw: Float) = (raw * scaleY).toInt().coerceIn(0, vdH - 1)

                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> InputControlUtils.downSync(
                                mapX(event.x), mapY(event.y), displayId
                            )
                            MotionEvent.ACTION_MOVE -> InputControlUtils.moveSync(
                                mapX(event.getX(0)), mapY(event.getY(0)), displayId
                            )
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> InputControlUtils.upSync(
                                mapX(event.getX(event.actionIndex)),
                                mapY(event.getY(event.actionIndex)),
                                displayId
                            )
                        }
                        true
                    }
                }
            },
            update = { surfaceView ->
                val expectedSize = targetWidth to targetHeight
                if (surfaceView.tag != expectedSize) {
                    surfaceView.holder.setFixedSize(targetWidth, targetHeight)
                    surfaceView.tag = expectedSize
                }
            }
        )
    }
}