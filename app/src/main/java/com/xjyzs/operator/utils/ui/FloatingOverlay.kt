package com.xjyzs.operator.utils.ui

import android.view.View
import com.xjyzs.operator.utils.data.OverlayController
import com.xjyzs.operator.utils.execute.awaitFrame
import com.xjyzs.operator.utils.execute.waitForTouchThroughEnabled
import com.xjyzs.operator.utils.execute.waitForViewGone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.view.isVisible
import kotlin.time.Duration.Companion.milliseconds

class FloatingOverlay(private val view: View) : OverlayController {
    private val hideMutex = Mutex()

    override suspend fun <T> withHidden(block: suspend () -> T): T = hideMutex.withLock {
        var saved = 0f
        var hidden = false
        try {
            withContext(Dispatchers.Main.immediate) {
                saved = view.translationX.takeIf { it != HIDDEN_TRANSLATION_X } ?: 0f
                view.translationX = HIDDEN_TRANSLATION_X
                hidden = true
                if (view.isAttachedToWindow &&
                    view.isVisible &&
                    view.windowVisibility == View.VISIBLE
                ) {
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

    override suspend fun <T> withTouchThroughEnabled(block: suspend () -> T): T {
        try {
            withContext(Dispatchers.Main.immediate) {
                if (view.isAttachedToWindow &&
                    view.isVisible &&
                    view.windowVisibility == View.VISIBLE
                ) {
                    withTimeoutOrNull(FRAME_WAIT_TIMEOUT_MS.milliseconds) {
                        waitForTouchThroughEnabled(view)
                        awaitFrame()
                        awaitFrame()
                    }
                }
            }
            return block()
        } finally {
        }
    }

    companion object {
        internal const val HIDDEN_TRANSLATION_X = 114514f
        private const val FRAME_WAIT_TIMEOUT_MS = 300L
    }
}