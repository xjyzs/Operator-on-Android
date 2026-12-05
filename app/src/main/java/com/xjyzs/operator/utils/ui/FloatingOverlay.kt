package com.xjyzs.operator.utils.ui

import android.content.Context
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import androidx.core.view.isVisible
import com.xjyzs.operator.utils.data.OverlayController
import com.xjyzs.operator.utils.execute.awaitFrame
import com.xjyzs.operator.utils.execute.waitForViewGone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

class FloatingOverlay(private val view: View) : OverlayController {
    private val hideMutex = Mutex()
    private val touchMutex = Mutex()

    override suspend fun <T> withHidden(block: suspend () -> T): T = hideMutex.withLock {
        var saved = 0f
        var hidden = false
        try {
            withContext(Dispatchers.Main.immediate) {
                saved = view.translationX.takeIf { it != HIDDEN_TRANSLATION_X } ?: 0f
                view.translationX = HIDDEN_TRANSLATION_X
                hidden = true
                if (view.isAttachedToWindow && view.isVisible && view.windowVisibility == View.VISIBLE) {
                    withTimeoutOrNull(FRAME_WAIT_TIMEOUT_MS.milliseconds) {
                        waitForViewGone(view)
                        awaitFrame()
                        awaitFrame()
                    }
                }
            }
            return@withLock block()
        } finally {
            if (hidden) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (view.translationX == HIDDEN_TRANSLATION_X) {
                        view.translationX = saved
                        view.invalidate()
                    }
                }
            }
        }
    }

    override suspend fun <T> withTouchThroughEnabled(block: suspend () -> T): T =
        touchMutex.withLock {
            try {
                withContext(Dispatchers.Main.immediate) {
                    setTouchThroughAndAwait(view, enabled = true)
                }
                return@withLock block()
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    setTouchThroughAndAwait(view, enabled = false)
                }
            }
        }

    override fun disableTouchThrough() {
        setTouchThrough(view, false)
    }

    companion object {
        internal const val HIDDEN_TRANSLATION_X = 114514f
        private const val FRAME_WAIT_TIMEOUT_MS = 300L
    }
}

private suspend fun setTouchThroughAndAwait(view: View, enabled: Boolean) {
    if (!setTouchThrough(view, enabled)) return
    val root = view.rootView
    if (!root.isAttachedToWindow || !root.isVisible || root.windowVisibility != View.VISIBLE) return

    withTimeoutOrNull(300.milliseconds) {
        repeat(4) { awaitFrame() }
    }
}

fun setTouchThrough(view: View, enabled: Boolean): Boolean {
    val root = view.rootView
    val params = root.layoutParams as? WindowManager.LayoutParams ?: return false
    val current = (params.flags and FLAG_NOT_TOUCHABLE) != 0
    if (current == enabled) return false
    params.flags = if (enabled) {
        params.flags or FLAG_NOT_TOUCHABLE
    } else {
        params.flags and FLAG_NOT_TOUCHABLE.inv()
    }
    if (root.isAttachedToWindow) {
        val wm = root.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.updateViewLayout(root, params) }
        return true
    }
    return false
}