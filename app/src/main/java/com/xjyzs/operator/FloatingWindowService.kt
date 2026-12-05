package com.xjyzs.operator

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.Process.killProcess
import android.os.Process.myPid
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.xjyzs.operator.ui.FloatingPanel
import com.xjyzs.operator.ui.applyFloatingPanelPosition
import com.xjyzs.operator.ui.theme.OperatorTheme
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.MyLifecycleOwner
import com.xjyzs.operator.utils.NotificationUtils
import com.xjyzs.operator.utils.data.ChatRepository
import com.xjyzs.operator.utils.data.DisplayMetricsStore.height
import com.xjyzs.operator.utils.data.DisplayMetricsStore.width
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.execute.ActionFeedback
import com.xjyzs.operator.utils.execute.CPUFreq
import com.xjyzs.operator.utils.execute.CapturedLayout
import com.xjyzs.operator.utils.execute.Thumb
import com.xjyzs.operator.utils.execute.UIElement
import com.xjyzs.operator.utils.execute.ensureAppsInit
import com.xjyzs.operator.utils.execute.getAppName
import com.xjyzs.operator.utils.execute.getCurrentPkg
import com.xjyzs.operator.utils.execute.preview
import com.xjyzs.operator.utils.execute.screenshot
import com.xjyzs.operator.utils.execute.uiError
import com.xjyzs.operator.utils.ui.FloatingOverlay
import com.xjyzs.operator.utils.ui.setTouchThrough
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds
import android.graphics.Color as AndroidColor

@SuppressLint("AccessibilityPolicy")
class FloatingWindowService : AccessibilityService() {
    companion object {
        // 无障碍服务是否正在运行
        @Volatile
        var isRunning = false
            private set

        private const val MAX_COLLECTED_TOASTS = 50
        private val WS = Regex("\\s+")
        private val OPEN_BRACKET_WS = Regex("([(\\[{（【])\\s+")
        private val CLOSE_BRACKET_WS = Regex("\\s+([)\\]}）】])")
        private val toastLock = Any()
        private val collectedToasts = ArrayList<String>()

        internal fun cutText(s: String, max: Int, cutLongTxt: Boolean) =
            if (cutLongTxt && s.length > max) s.take(max) + "…" else s

        internal fun cleanText(s: CharSequence?, max: Int, cutLongTxt: Boolean = true): String {
            if (s.isNullOrBlank()) return ""
            var t = s.toString()
            if (t.length > 100 && "base64," in t) return ""
            t = t.filter { Character.getType(it) != Character.PRIVATE_USE.toInt() }
            t = WS.replace(t, " ").trim()
            t = OPEN_BRACKET_WS.replace(t, "$1")
            t = CLOSE_BRACKET_WS.replace(t, "$1")
            return cutText(t, max, cutLongTxt)
        }

        internal fun extractToastText(
            texts: List<CharSequence?>?,
            contentDescription: CharSequence? = null,
            appNames: Collection<String> = emptyList()
        ): String {
            val normalizedNames =
                appNames.map { WS.replace(it, " ").trim() }.filter { it.isNotEmpty() }.distinct()
                    .sortedByDescending { it.length }

            val items =
                texts.orEmpty().mapNotNull { it?.toString() }.map { WS.replace(it, " ").trim() }
                    .filter { it.isNotEmpty() }.toMutableList()

            while (items.size > 1 && normalizedNames.any {
                    items.last().equals(it, ignoreCase = true)
                }) {
                items.removeAt(items.lastIndex)
            }

            val raw = if (items.isNotEmpty()) {
                items.joinToString(" ")
            } else {
                contentDescription?.toString()?.let { WS.replace(it, " ").trim() }.orEmpty()
            }
            if (raw.isEmpty() || normalizedNames.isEmpty()) return raw

            for (name in normalizedNames) {
                if (raw.length > name.length && raw.endsWith(name, ignoreCase = true)) {
                    val splitIdx = raw.length - name.length
                    if (raw[splitIdx - 1].isWhitespace()) {
                        val stripped = raw.substring(0, splitIdx).trimEnd()
                        if (stripped.isNotEmpty()) return stripped
                    }
                }
            }
            return raw
        }

        internal fun recordToast(text: String) {
            val normalized = WS.replace(text, " ").trim()
            if (normalized.isEmpty()) return
            synchronized(toastLock) {
                if (collectedToasts.lastOrNull() == normalized) return
                if (collectedToasts.size >= MAX_COLLECTED_TOASTS) {
                    collectedToasts.removeAt(0)
                }
                collectedToasts.add(normalized)
            }
        }

        fun consumeToasts(): List<String> = synchronized(toastLock) {
            if (collectedToasts.isEmpty()) return emptyList()
            val result = ArrayList(collectedToasts)
            collectedToasts.clear()
            result
        }

        fun clearToasts() {
            synchronized(toastLock) {
                collectedToasts.clear()
            }
        }

        @Volatile
        var instance: FloatingWindowService? = null

        fun getRawLayout(
            displayId: Int? = null, currentAppPackageName: String, cutLongTxt: Boolean = true
        ): CapturedLayout {
            if (SharedState.isIgnoreAppLayout(currentAppPackageName)) {
                return CapturedLayout(emptyList(), false)
            }
            val service = instance ?: return CapturedLayout(emptyList(), false)
            return service.captureRawLayout(displayId, cutLongTxt)
        }

        internal fun extractQueryAffixes(text: String): Pair<String, String> {
            val normalized = cleanText(text, Int.MAX_VALUE, cutLongTxt = false)
            if (normalized.isEmpty()) return "" to ""
            return normalized.take(8) to normalized.takeLast(8)
        }

        internal fun countOccurrencesInLayout(layout: CapturedLayout?, sub: String): Int {
            if (layout == null || sub.isEmpty()) return 0
            var total = 0
            for (el in layout.elements) {
                val label = el.label
                if (label.length < sub.length) continue
                var idx = 0
                while (true) {
                    val found = label.indexOf(sub, idx)
                    if (found < 0) break
                    total++
                    idx = found + sub.length
                }
            }
            return total
        }

        internal suspend fun verifyAutoInputInternal(
            text: String,
            beforePkg: String,
            ignoreBeforeLayout: Boolean,
            beforeLayout: CapturedLayout?,
            beforeScreenshot: String,
            attempted: Boolean,
            waitForStable: suspend (String) -> Unit,
            getAfterPkg: suspend () -> String,
            isIgnoreLayout: (String) -> Boolean,
            captureAfterLayout: suspend () -> CapturedLayout,
            captureAfterScreenshot: suspend () -> String,
            decodeThumb: suspend (String) -> Thumb?,
            hasVisualChange: suspend (Thumb?, String) -> Boolean,
            delayMs: suspend (Long) -> Unit = { delay(it.milliseconds) },
            recordNote: (String) -> Unit = { AgentController.recordToolNote(it) }
        ): Boolean {
            val (prefix, suffix) = extractQueryAffixes(text)
            val beforePrefixCount = countOccurrencesInLayout(beforeLayout, prefix)
            val beforeSuffixCount = countOccurrencesInLayout(beforeLayout, suffix)

            waitForStable(beforePkg)
            val afterPkg = getAfterPkg()
            val ignoreAfterLayout = isIgnoreLayout(afterPkg)

            if (!ignoreBeforeLayout && !ignoreAfterLayout && beforeLayout?.errorText == null && (prefix.isNotEmpty() || suffix.isNotEmpty())) {
                val afterLayout = captureAfterLayout()
                if (afterLayout.errorText == null) {
                    val afterPrefixCount = countOccurrencesInLayout(afterLayout, prefix)
                    val afterSuffixCount = countOccurrencesInLayout(afterLayout, suffix)
                    if ((prefix.isNotEmpty() && afterPrefixCount > beforePrefixCount) || (suffix.isNotEmpty() && afterSuffixCount > beforeSuffixCount)) {
                        recordNote("type(\"${text.preview()}\") ok")
                        return true
                    }
                }
            }

            val beforeThumb = decodeThumb(beforeScreenshot)
            if (beforeThumb == null) {
                recordNote("Input attempted; verify on screen.")
                return attempted
            }

            var changed = false
            for (attempt in 0 until 5) {
                if (attempt > 0) delayMs(100L)
                val afterScreenshot = captureAfterScreenshot()
                changed = hasVisualChange(beforeThumb, afterScreenshot)
                if (changed) break
            }

            if (changed) {
                recordNote("Input attempted; verify on screen.")
                return true
            }

            uiError("type", "No screen change detected after input", "Tap the text field first.")
        }

        suspend fun performAutoInput(
            text: String, displayId: Int = 0, clear: Boolean = true
        ): Boolean {
            return instance?.performAutoInput(text, displayId, clear) ?: false
        }

        suspend fun captureScreenForWeb(): String {
            return try {
                val targetDisplayId =
                    if (SharedState._usesVirtualDisplay.value && InputControlUtils.displayId != -1) {
                        InputControlUtils.displayId
                    } else 0
                screenshot(targetDisplayId)
            } catch (_: Exception) {
                ""
            }
        }
    }

    private lateinit var lifecycleOwner: MyLifecycleOwner
    private lateinit var mWindowManager: WindowManager
    private lateinit var mFloatingView: View
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var wakeLock: PowerManager.WakeLock
    val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var isWindowFocusable = false
    private var overlayInitialized = false
    private var isServiceDestroyed = false

    override fun onCreate() {
        super.onCreate()
        instance = this

        // 广播接收器
        val filter = IntentFilter().apply {
            addAction("ACTION_SHOW_FLOATING")
            addAction("ACTION_HIDE_FLOATING")
            addAction("ACTION_ENABLE_TOUCH_THROUGH")
            addAction("ACTION_DISABLE_TOUCH_THROUGH")
            addAction("ACTION_KILL_SELF")
            addAction("ACTION_UPDATE_FLOATING_STATE")
        }
        registerReceiver(
            showFloatingReceiver,
            filter,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RECEIVER_EXPORTED else 0
        )

        // 初始化通知
        NotificationUtils.createChannels(this)
        val waitingText = getString(R.string.waiting_for_command)
        startForeground(
            NotificationUtils.NOTIFICATION_ID,
            NotificationUtils.build(this, waitingText, waitingText)
        )

        // 唤醒锁
        val powerManager = this.getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "Operator::VirtualDisplayWakeLock"
        )
        wakeLock.acquire()

        // 延后到主线程空闲时再构建悬浮窗 ComposeView，避免阻塞应用冷启动
        Looper.myQueue().addIdleHandler {
            if (!isServiceDestroyed) {
                ensureOverlayInitialized()
                serviceScope.launch {
                    ChatRepository.init(applicationContext)
                    ensureAppsInit(applicationContext)
                }
            }
            false
        }
    }

    private fun ensureOverlayInitialized() {
        if (overlayInitialized || isServiceDestroyed) return
        overlayInitialized = true

        lifecycleOwner = MyLifecycleOwner().apply {
            mSavedStateRegistryController.performRestore(null)
            mLifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
        lifecycleOwner.onStart()

        mWindowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        layoutParams = WindowManager.LayoutParams(
            WRAP_CONTENT,
            WRAP_CONTENT,
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            applyFloatingPanelPosition(this@FloatingWindowService)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutParams.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        mFloatingView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setContent {
                OperatorTheme {
                    FloatingPanel(
                        mFloatingView, layoutParams as WindowManager.LayoutParams, mWindowManager
                    )
                }
            }
        }
        val apiPref = getSharedPreferences("api", MODE_PRIVATE)
        if (apiPref.getBoolean("overlayEnabled", true)) {
            mWindowManager.addView(
                mFloatingView, layoutParams
            )
            isViewAdded = true
        }
        SharedState.overlay = FloatingOverlay(mFloatingView)

        setupKeyboardListener()
    }

    suspend fun performAutoInput(
        text: String, targetDisplayId: Int, clear: Boolean = true
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }
        if (text.isEmpty() && !clear) {
            return true
        }

        val beforePkg = getCurrentPkg(targetDisplayId)
        val ignoreBeforeLayout = SharedState.isIgnoreAppLayout(beforePkg)
        val beforeLayout = if (!ignoreBeforeLayout) {
            withContext(Dispatchers.IO) { captureRawLayout(targetDisplayId, cutLongTxt = false) }
        } else null
        val beforeScreenshot = screenshot(targetDisplayId)

        val attempted = tryInputText(text, targetDisplayId, clear)

        return verifyAutoInputInternal(
            text = text,
            beforePkg = beforePkg,
            ignoreBeforeLayout = ignoreBeforeLayout,
            beforeLayout = beforeLayout,
            beforeScreenshot = beforeScreenshot,
            attempted = attempted,
            waitForStable = { pkg -> CPUFreq.waitForPageStable(packageName = pkg) },
            getAfterPkg = { getCurrentPkg(targetDisplayId) },
            isIgnoreLayout = { pkg -> SharedState.isIgnoreAppLayout(pkg) },
            captureAfterLayout = {
                withContext(Dispatchers.IO) {
                    captureRawLayout(targetDisplayId, cutLongTxt = false)
                }
            },
            captureAfterScreenshot = { screenshot(targetDisplayId) },
            decodeThumb = { dataUrl ->
                withContext(Dispatchers.Default) { ActionFeedback.decodeThumbnail(dataUrl) }
            },
            hasVisualChange = { beforeThumb, afterScreenshot ->
                withContext(Dispatchers.Default) {
                    ActionFeedback.hasVisualChange(beforeThumb, afterScreenshot)
                }
            })
    }

    private fun tryInputText(text: String, targetDisplayId: Int, clear: Boolean): Boolean {
        // Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val inputMethod = this.inputMethod
                val inputConnection = inputMethod?.currentInputConnection
                if (inputConnection != null) {
                    if (clear) {
                        inputConnection.performContextMenuAction(android.R.id.selectAll)
                        inputConnection.commitText("", 1, null)
                        inputConnection.deleteSurroundingText(100_000, 100_000)
                    }
                    inputConnection.commitText(text, 1, null)
                    return true
                }
            } catch (_: Exception) {
            }
        }

        // 其他情况
        val displays = windowsOnAllDisplays
        val virtualWindows = displays.get(targetDisplayId)
        var targetNode: AccessibilityNodeInfo? = null
        if (!virtualWindows.isNullOrEmpty()) {
            for (window in virtualWindows) {
                val rootNode = window.root ?: continue
                targetNode = findFocusedNodeManually(rootNode)
                rootNode.recycle()

                if (targetNode != null) {
                    break
                }
            }
        }

        return try {
            var success = false
            if (targetNode != null && (clear || !targetNode.isPassword)) {
                val newText = if (clear) {
                    text
                } else {
                    val isShowingHint = Build.VERSION.SDK_INT >= 26 && targetNode.isShowingHintText
                    val existing = if (isShowingHint) "" else targetNode.text?.toString().orEmpty()
                    val selStart = targetNode.textSelectionStart
                    val selEnd = targetNode.textSelectionEnd
                    if (selStart >= 0 && selEnd >= selStart && selEnd <= existing.length) {
                        existing.substring(0, selStart) + text + existing.substring(selEnd)
                    } else {
                        existing + text
                    }
                }
                val arguments = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText
                    )
                }
                success = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            }
            if (!success) success = performPasteFallback(this, text, targetDisplayId, clear)
            success
        } catch (_: Exception) {
            performPasteFallback(this, text, targetDisplayId, clear)
        } finally {
            targetNode?.recycle()
        }
    }

    private fun findFocusedNodeManually(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isFocused) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFocusedNodeManually(child)
            child.recycle()
            if (found != null) {
                return found
            }
        }
        return null
    }

    private fun performPasteFallback(
        context: Context, text: String, targetDisplayId: Int, clear: Boolean = true
    ): Boolean {
        val clipboard =
            context.getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return false

        // 备份当前剪贴板
        val previousClip = clipboard.primaryClip

        val clip = ClipData.newPlainText("paste", text)
        clipboard.setPrimaryClip(clip)
        if (clear) {
            InputControlUtils.pasteShortcut(targetDisplayId)
        } else {
            InputControlUtils.pressKeyCombo(
                intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_V), targetDisplayId
            )
        }

        // 还原剪贴板
        if (previousClip != null) {
            clipboard.setPrimaryClip(previousClip)
        }

        return true
    }

    private fun updateOverlayTouchFlags(flags: Int) {
        layoutParams.flags = flags
        if (isViewAdded) {
            try {
                mWindowManager.updateViewLayout(mFloatingView, layoutParams)
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun terminateService() {
        stopForeground(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            disableSelf()
        } else {
            stopSelf()
        }
        killProcess(myPid())
        exitProcess(0)
    }

    private val showFloatingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == "ACTION_KILL_SELF") {
                cleanup()
                terminateService()
            }
            ensureOverlayInitialized()
            if (!overlayInitialized) return
            when (action) {
                "ACTION_SHOW_FLOATING" -> mFloatingView.visibility = View.VISIBLE
                "ACTION_HIDE_FLOATING" -> mFloatingView.visibility = View.GONE
                "ACTION_ENABLE_TOUCH_THROUGH" -> {
                    setTouchThrough(mFloatingView, true)
                    updateOverlayTouchFlags(layoutParams.flags or FLAG_NOT_TOUCHABLE)
                }

                "ACTION_DISABLE_TOUCH_THROUGH" -> {
                    setTouchThrough(mFloatingView, false)
                    updateOverlayTouchFlags(layoutParams.flags and FLAG_NOT_TOUCHABLE.inv())
                }

                "ACTION_UPDATE_FLOATING_STATE" -> {
                    val enabled = intent.getBooleanExtra("enabled", true)
                    if (enabled) {
                        if (!isViewAdded) {
                            try {
                                layoutParams.flags = layoutParams.flags and FLAG_NOT_TOUCHABLE.inv()
                                mWindowManager.addView(mFloatingView, layoutParams)
                                isViewAdded = true
                            } catch (_: Exception) {
                            }
                        }
                    } else {
                        if (isViewAdded) {
                            try {
                                mWindowManager.removeView(mFloatingView)
                            } catch (_: Exception) {
                            }
                            isViewAdded = false
                        }
                    }
                }
            }
        }
    }

    private fun cleanup() {
        isServiceDestroyed = true
        isRunning = false
        instance = null
        clearToasts()
        appNameCache.clear()
        WebRemoteServer.stop()
        com.xjyzs.operator.utils.execute.UiJsExecutor.resetAsync()
        serviceScope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        InputControlUtils.release()
        if (isViewAdded && overlayInitialized) {
            try {
                layoutListener?.let { mFloatingView.viewTreeObserver.removeOnGlobalLayoutListener(it) }
                mWindowManager.removeView(mFloatingView)
            } catch (_: Exception) {
            }
            isViewAdded = false
        }
        SharedState.overlay = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        cleanup()
        try {
            unregisterReceiver(showFloatingReceiver)
        } catch (_: Exception) {
        }
        terminateService()
    }

    override fun onDestroy() {
        super.onDestroy()
        cleanup()
        try {
            unregisterReceiver(showFloatingReceiver)
        } catch (_: Exception) {
        }
    }

    private val appNameCache = ConcurrentHashMap<String, Set<String>>()

    private fun resolveAppNames(packageName: String?): Set<String> {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return emptySet()
        val cached = appNameCache[pkg]
        val fromRepo = getAppName(pkg).takeIf { it != pkg }
        if (cached != null) {
            return if (fromRepo != null && fromRepo !in cached) cached + fromRepo else cached
        }
        val names = LinkedHashSet<String>()
        if (fromRepo != null) names.add(fromRepo)
        try {
            val pm = packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getApplicationInfo(pkg, 0)
            }
            appInfo.loadLabel(pm).toString().trim().takeIf { it.isNotEmpty() }
                ?.let { names.add(it) }
        } catch (_: Exception) {
        }
        try {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                `package` = pkg
            }
            val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                pm.queryIntentActivities(intent, 0)
            }
            for (ri in activities) {
                ri.loadLabel(pm).toString().trim().takeIf { it.isNotEmpty() }?.let { names.add(it) }
            }
        } catch (_: Exception) {
        }
        val result = names.toSet()
        if (result.isNotEmpty()) {
            appNameCache[pkg] = result
        }
        return result
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) return
        if (event.parcelableData is Notification) return
        val cls = event.className?.toString().orEmpty()
        if (!cls.contains("Toast", ignoreCase = true)) return
        val eventPkg = event.packageName?.toString()
        val appNames = LinkedHashSet<String>()
        appNames.addAll(resolveAppNames(eventPkg))
        if (eventPkg.isNullOrBlank() || eventPkg == "com.android.systemui") {
            val root = try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            }
            if (root != null) {
                try {
                    appNames.addAll(resolveAppNames(root.packageName?.toString()))
                } finally {
                    recycleCompat(root)
                }
            }
        }
        val text = extractToastText(event.text, event.contentDescription, appNames)
        if (text.isNotEmpty()) {
            recordToast(text)
        }
    }

    override fun onInterrupt() {}

    fun captureRawLayout(displayId: Int? = null, cutLongTxt: Boolean = true): CapturedLayout {
        val rootNode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val targetId = displayId ?: 0
            val displayWindows = windowsOnAllDisplays.get(targetId) ?: emptyList()
            val appWindow =
                displayWindows.find { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                    ?: displayWindows.firstOrNull { it.root != null }
            appWindow?.root ?: if (targetId == 0) rootInActiveWindow else null
        } else {
            rootInActiveWindow
        } ?: return CapturedLayout(
            emptyList(), false
        )

        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val tree = buildTree(
            rootNode,
            null,
            0,
            BuildCtx(MAX_NODES, MAX_OFFSCREEN_NODES, MAX_INVISIBLE_NODES, cutLongTxt, w, h),
            isRoot = true
        ) ?: return CapturedLayout(emptyList(), false)

        val minPx = (4 * resources.displayMetrics.density).toInt().coerceAtLeast(3)
        val elements = extractElements(tree, width, height, minPx, cutLongTxt)
        val uiElements = elements.map { e ->
            val nx = (e.px * 999L / w).toInt().coerceIn(0, 999)
            val ny = (e.py * 999L / h).toInt().coerceIn(0, 999)
            val nLeft = (e.rect.left * 999L / w).toInt().coerceIn(0, 999)
            val nTop = (e.rect.top * 999L / h).toInt().coerceIn(0, 999)
            val nRight = (e.rect.right * 999L / w).toInt().coerceIn(0, 999)
            val nBottom = (e.rect.bottom * 999L / h).toInt().coerceIn(0, 999)
            UIElement(
                type = e.type,
                label = e.label,
                flags = e.flags,
                idHint = e.idHint,
                nx = nx,
                ny = ny,
                nLeft = nLeft,
                nTop = nTop,
                nRight = nRight,
                nBottom = nBottom,
                interactive = e.interactive,
                isOut = e.isOut,
                rendered = render(e, w, h),
                resId = e.resId,
                className = e.className,
                treePath = e.treePath,
                inScroll = e.inScroll,
                scrollContainerId = e.scrollContainerId,
                rowKey = e.rowKey
            )
        }
        return CapturedLayout(
            uiElements, checkAccessibilityReadable(elements, w, h)
        )
    }

    private val MAX_DEPTH = 50
    private val MAX_NODES = 1500
    private val MAX_OFFSCREEN_NODES = 300
    private val MAX_INVISIBLE_NODES = 500
    private val MAX_INTERACTIVE = 100
    private val MAX_TEXT = 200
    private val CURRENCY = "¥￥\$€£₩"
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val OBFUSCATED_ID = Regex("^(?:[a-z]{1,2}|[a-z]?\\d+[a-z]?\\d*)$")
    private val GRID = doubleArrayOf(0.5, 0.25, 0.75, 0.1, 0.9)

    private class BuildCtx(
        var left: Int,
        var offscreenLeft: Int,
        var invisibleLeft: Int,
        val cutLongTxt: Boolean,
        val w: Int,
        val h: Int
    )

    private class UiNode(
        val rect: Rect,
        val type: String,
        val label: String,
        val roleDesc: String,
        val idHint: String,
        val clickable: Boolean,
        var editable: Boolean,
        var emptyInput: Boolean,
        var scroll: String,
        val checkState: Int,
        val selected: Boolean,
        val enabled: Boolean,
        val invisible: Boolean = false,
        var hidden: String = "",
        var hasHint: Boolean = false,
        var fromEditCls: Boolean = false,
        var absorbed: Boolean = false,
        val resId: String = "",
        val className: String = "",
        val childIndex: Int = 0,
        val inScroll: Boolean = false,
        val rawScrollable: Boolean = false
    ) {
        val children = ArrayList<UiNode>(2)
        var parent: UiNode? = null
        var order = 0
        var hasInteractiveDesc = false
        val interactive get() = clickable || editable
        val area get() = rect.width().toLong() * rect.height()
    }

    private class Cand(val node: UiNode, var label: String, val coversChildren: Boolean)

    private class LayoutEl(
        var type: String,
        var label: String,
        var flags: String,
        var idHint: String,
        var px: Int,
        var py: Int,
        val rect: Rect,
        var interactive: Boolean,
        var isOut: Boolean = false,
        var isHidden: Boolean = false,
        var resId: String = "",
        var className: String = "",
        var treePath: String = "",
        var inScroll: Boolean = false,
        var scrollContainerId: String = "",
        var rowKey: String = ""
    )

    private data class NodeFingerprintMeta(
        val treePath: String, val scrollContainerId: String, val rowKey: String
    )

    private val BTN_ID_RE = Regex(
        "(^|_)(btn|button|submit|confirm|send|clear|close|del|delete|icon)($|_)",
        RegexOption.IGNORE_CASE
    )
    private val EDIT_ID_RE = Regex(
        "(edit|input|search_?bar|search_?box|search_?tv|search_?text|comment_?box|msg_?input|chat_?input|(^|_)et(_|$)|(^|_)edt(_|$))",
        RegexOption.IGNORE_CASE
    )
    private val PLACEHOLDER_RE = Regex(
        "^(请?输入|点[此击]输入|写评论|写点什么|说点什么|发表评论|发一条评论|发消息|给.+发消息|添加评论|搜索\\.\\.\\.|搜索…|搜索你想|大家都在搜|搜一搜|搜索(?!历史|结果|设置|记录|热词|排行)[\\u4e00-\\u9fa5A-Za-z0-9]{2,8}$|search\\.\\.\\.|search…|search\\s+(for\\s+)?\\S+|enter\\s+\\S+|type\\s+(a\\s+|here|\\S+)|add\\s+(a\\s+)?comment|write\\s+(a\\s+|something))",
        RegexOption.IGNORE_CASE
    )

    private fun buildTree(
        node: AccessibilityNodeInfo,
        parent: UiNode?,
        depth: Int,
        ctx: BuildCtx,
        isRoot: Boolean = false,
        inScroll: Boolean = false,
        allowInvisibleOffscreen: Boolean = false,
        allowInvisibleOnscreen: Boolean = false,
        childIndex: Int = 0
    ): UiNode? {
        if (!isRoot && !allowInvisibleOffscreen && !allowInvisibleOnscreen && !node.isVisibleToUser) return null
        if (depth > MAX_DEPTH) return null
        when {
            allowInvisibleOffscreen -> {
                if (ctx.offscreenLeft <= 0) return null
                ctx.offscreenLeft--
            }

            allowInvisibleOnscreen -> {
                if (ctx.invisibleLeft <= 0) return null
                ctx.invisibleLeft--
            }

            else -> {
                if (ctx.left <= 0) return null
                ctx.left--
            }
        }

        val rect = Rect().also { node.getBoundsInScreen(it) }
        val actions = node.actionList
        val hasClickAction = actions.contains(AccessibilityAction.ACTION_CLICK)
        val hasSetTextAction = actions.contains(AccessibilityAction.ACTION_SET_TEXT)
        val cls = node.className?.toString().orEmpty()
        val isEditCls = cls.contains("EditText")
        val enabled = node.isEnabled
        val focusable = node.isFocusable
        val showingHint = Build.VERSION.SDK_INT >= 26 && node.isShowingHintText
        val hasHintOnly =
            Build.VERSION.SDK_INT >= 26 && !node.hintText.isNullOrEmpty() && node.text.isNullOrEmpty()
        val inputType = node.inputType

        val roleDesc = cleanText(
            node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription"),
            MAX_INTERACTIVE,
            ctx.cutLongTxt
        )
        val roleLower = roleDesc.lowercase()
        val isTextboxRole =
            roleLower.contains("edit") || roleLower.contains("textbox") || roleLower.contains("text box") || roleLower.contains(
                "text field"
            ) || roleLower.contains("searchbox") || roleLower.contains("编辑框") || roleLower.contains(
                "输入框"
            ) || roleLower.contains("文本框")

        val rawClickable = node.isClickable || node.isCheckable || hasClickAction

        // 真实可输入判定：必须 enabled；EditText 必须同时具备 isEditable + ACTION_SET_TEXT + focusable
        val editable = enabled && when {
            isEditCls -> node.isEditable && hasSetTextAction && focusable
            else -> hasSetTextAction || (node.isEditable && focusable) || (inputType != android.text.InputType.TYPE_NULL && (focusable || rawClickable)) || showingHint || (isTextboxRole && (focusable || rawClickable))
        }

        // 禁用或只读展示型 EditText（如 <textarea readonly>）不保留 clickable，避免被误渲染为 [Btn]
        // 例外：enabled && !focusable && rawClickable（常见的点击弹出选择器 EditText）保留为 [Btn]
        val isReadOnlyDisplayEdit = isEditCls && !editable && (!enabled || focusable)
        val clickable = if (isReadOnlyDisplayEdit) false else rawClickable

        val rawScroll = scrollDirs(node)
        val resId = node.viewIdResourceName?.trim().orEmpty()
        val u = UiNode(
            rect = rect,
            type = shortType(cls),
            label = ownLabel(node, ctx.cutLongTxt),
            roleDesc = roleDesc,
            idHint = idHintFromResId(resId),
            clickable = clickable,
            editable = editable,
            emptyInput = editable && (node.text.isNullOrEmpty() || showingHint),
            scroll = rawScroll,
            checkState = if (!node.isCheckable) 0 else if (node.isChecked) 2 else 1,
            selected = node.isSelected,
            enabled = enabled,
            invisible = !isRoot && !node.isVisibleToUser && !allowInvisibleOffscreen,
            resId = resId,
            className = cls,
            childIndex = childIndex,
            inScroll = inScroll,
            rawScrollable = shortType(cls) == "Scroll" || rawScroll.isNotEmpty() || node.isScrollable
        ).also {
            it.parent = parent
            it.hasHint = hasHintOnly
            it.fromEditCls = isEditCls
        }

        val inScrollHere = inScroll || u.rawScrollable
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (!c.isVisibleToUser) {
                    val cRect = if (ctx.offscreenLeft > 0 || ctx.invisibleLeft > 0) {
                        Rect().also { c.getBoundsInScreen(it) }
                    } else null

                    val validRect = cRect != null && cRect.width() > 0 && cRect.height() > 0
                    val isOffscreen = validRect && visibleRect(cRect!!, ctx.w, ctx.h) == null

                    if (isOffscreen && inScrollHere && ctx.offscreenLeft > 0) {
                        buildTree(
                            c,
                            u,
                            depth + 1,
                            ctx,
                            inScroll = true,
                            allowInvisibleOffscreen = true,
                            childIndex = i
                        )?.let { u.children.add(it) }
                    } else if (validRect && !isOffscreen) {
                        if (u.interactive && u.label.isEmpty() && (!ctx.cutLongTxt || u.hidden.length < 100)) {
                            u.hidden = (u.hidden + " " + harvestLabel(
                                c, cutLongTxt = ctx.cutLongTxt
                            )).trim()
                        }
                        if (ctx.invisibleLeft > 0) {
                            buildTree(
                                c,
                                u,
                                depth + 1,
                                ctx,
                                inScroll = inScrollHere,
                                allowInvisibleOnscreen = true,
                                childIndex = i
                            )?.let { u.children.add(it) }
                        }
                    }
                } else {
                    buildTree(
                        c, u, depth + 1, ctx, inScroll = inScrollHere, childIndex = i
                    )?.let { u.children.add(it) }
                }
            } finally {
                recycleCompat(c)
            }
        }
        u.hasInteractiveDesc = u.children.any { it.interactive || it.hasInteractiveDesc }
        return u
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(n: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) try {
            n.recycle()
        } catch (_: Exception) {
        }
    }

    private fun shortType(cls: String) = when {
        cls.contains("Button") -> "Btn"
        cls.contains("ImageView") -> "Img"
        cls.contains("CheckBox") -> "Check"
        cls.contains("Switch") || cls.contains("Toggle") -> "Switch"
        cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView") || cls.contains(
            "ViewPager"
        ) -> "Scroll"

        cls.contains("TextView") || cls.contains("EditText") -> "Text"
        else -> "View"
    }

    private fun hasReadableText(s: String): Boolean = s.any {
        !it.isWhitespace() && it != '\u200B' && it != '\u200C' && it != '\u200D' && it != '\uFEFF' && it != '\uFFFC'
    }

    private fun ownLabel(n: AccessibilityNodeInfo, cutLongTxt: Boolean): String {
        val showingHint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
        if (n.isPassword && !n.text.isNullOrEmpty() && !showingHint) {
            val cleanedPwdText = cleanText(n.text, MAX_INTERACTIVE, cutLongTxt)
            if (hasReadableText(cleanedPwdText)) return "••••"
        }

        val interactive = n.isClickable || n.isCheckable || n.isEditable
        val max = if (interactive) MAX_INTERACTIVE else MAX_TEXT

        val c = ArrayList<CharSequence?>(14)
        c.add(n.text)
        c.add(n.contentDescription)
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                val method = n.javaClass.getMethod("getSupplementalDescription")
                c.add(method.invoke(n) as? CharSequence)
            } catch (_: Exception) {
            }
        }
        val extras = n.extras
        if (extras != null) {
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.SUPPLEMENTAL_DESCRIPTION_KEY"))
        }

        if (Build.VERSION.SDK_INT >= 26) c.add(n.hintText)
        if (extras != null) {
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.HINT_TEXT_KEY"))
        }
        if (Build.VERSION.SDK_INT >= 28) {
            c.add(n.tooltipText); c.add(n.paneTitle)
        }
        if (extras != null) {
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.TOOLTIP_TEXT_KEY"))
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.PANE_TITLE_KEY"))
        }
        if (Build.VERSION.SDK_INT >= 30) c.add(n.stateDescription)
        if (extras != null) {
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.STATE_DESCRIPTION_KEY"))
        }
        if (Build.VERSION.SDK_INT >= 34) c.add(n.containerTitle)

        for (x in c) {
            val cleaned = cleanText(x, max, cutLongTxt)
            if (hasReadableText(cleaned)) return cleaned
        }
        val lb = try {
            n.labeledBy
        } catch (_: Exception) {
            null
        }
        if (lb != null) {
            try {
                val lbLabel = ownLabel(lb, cutLongTxt)
                if (hasReadableText(lbLabel)) return cutText(lbLabel, max, cutLongTxt)
            } finally {
                recycleCompat(lb)
            }
        }
        return ""
    }

    /** 收集被剪掉（不可见）子树里的文字，只给无标签的可交互父节点提供标签 */
    private fun harvestLabel(
        n: AccessibilityNodeInfo,
        depth: Int = 0,
        budget: IntArray = intArrayOf(12),
        cutLongTxt: Boolean = true
    ): String {
        if (depth > 3 || budget[0]-- <= 0) return ""
        ownLabel(n, cutLongTxt).let { if (it.isNotEmpty()) return it }
        val parts = ArrayList<String>()
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                harvestLabel(c, depth + 1, budget, cutLongTxt).takeIf { it.isNotEmpty() }
                    ?.let { parts.add(it) }
            } finally {
                recycleCompat(c)
            }
        }
        return parts.joinToString(" ")
    }

    /** 资源 id 的语义名 */
    private fun idHintFromResId(resId: String): String {
        val id = resId.substringAfter("id/", "")
        return if (id.length >= 3 && !OBFUSCATED_ID.matches(id)) id else ""
    }

    /** 箭头滚动标识 */
    private fun scrollDirs(n: AccessibilityNodeInfo): String {
        if (!n.isScrollable) return ""
        val a = n.actionList
        val sb = StringBuilder()
        if (a.contains(AccessibilityAction.ACTION_SCROLL_UP)) sb.append('↑')
        if (a.contains(AccessibilityAction.ACTION_SCROLL_DOWN)) sb.append('↓')
        if (a.contains(AccessibilityAction.ACTION_SCROLL_LEFT)) sb.append('←')
        if (a.contains(AccessibilityAction.ACTION_SCROLL_RIGHT)) sb.append('→')
        if (sb.isEmpty()) {
            if (a.contains(AccessibilityAction.ACTION_SCROLL_BACKWARD)) sb.append('↑')
            if (a.contains(AccessibilityAction.ACTION_SCROLL_FORWARD)) sb.append('↓')
        }
        return sb.toString()
    }

    /** 滚动方向只在容器尺寸足够大时才有意义 */
    private fun effScroll(n: UiNode, w: Int, h: Int): String = n.scroll.filter {
        ((it == '↑' || it == '↓') && n.rect.height() >= h / 4) || ((it == '←' || it == '→') && n.rect.width() >= w / 4)
    }

    private fun tokens(s: String): List<String> =
        s.lowercase().split(TOKEN_SPLIT).filter { it.isNotEmpty() }

    private fun containsTokens(big: List<String>, small: List<String>): Boolean {
        if (small.isEmpty() || small.size > big.size) return false
        for (i in 0..big.size - small.size) {
            var ok = true
            for (j in small.indices) if (big[i + j] != small[j]) {
                ok = false; break
            }
            if (ok) return true
        }
        return false
    }

    private fun dedupeParts(parts: List<String>): List<String> {
        val toks = parts.map { tokens(it) }
        return parts.filterIndexed { i, _ ->
            toks[i].isEmpty() || toks.indices.none { j ->
                j != i && containsTokens(
                    toks[j], toks[i]
                ) && (toks[j].size > toks[i].size || (toks[j].size == toks[i].size && j < i))
            }
        }
    }

    private fun joinParts(parts: List<String>, max: Int, cutLongTxt: Boolean): String {
        val sb = StringBuilder()
        var prev = ""
        for (p in parts) {
            if (sb.isNotEmpty() && !(prev.length == 1 && prev[0] in CURRENCY)) sb.append(' ')
            sb.append(p)
            prev = p
        }
        return cutText(sb.toString(), max, cutLongTxt)
    }

    private fun isPureText(n: UiNode) =
        n.label.isNotEmpty() && n.children.isEmpty() && !n.interactive && n.scroll.isEmpty() && !n.selected && n.checkState == 0 && !n.invisible

    /** 同一行且间距小于字高的 0.4 倍，视为同一句话被拆成的行内片段 */
    private fun isInline(a: UiNode, b: UiNode): Boolean {
        val ov = minOf(a.rect.bottom, b.rect.bottom) - maxOf(a.rect.top, b.rect.top)
        val minH = minOf(a.rect.height(), b.rect.height())
        if (minH <= 0 || ov * 2 < minH) return false
        val gap = maxOf(b.rect.left - a.rect.right, a.rect.left - b.rect.right) // 兼容 RTL
        return gap <= minH * 0.4
    }

    /** 只合并同一父节点下"相邻"的行内片段，不同栏、不同列的间距远大于阈值，不会被合并 */
    private fun groupInlineText(n: UiNode, cutLongTxt: Boolean) {
        n.children.forEach { groupInlineText(it, cutLongTxt) }
        if (n.children.size < 2) return
        val out = ArrayList<UiNode>(n.children.size)
        var cur = ArrayList<UiNode>()
        fun flush() {
            if (cur.size >= 2) {
                val union = Rect(cur[0].rect).also { u -> cur.forEach { u.union(it.rect) } }
                out.add(
                    UiNode(
                        union,
                        "Text",
                        joinParts(dedupeParts(cur.map { it.label }), MAX_TEXT, cutLongTxt),
                        "",
                        "",
                        false,
                        false,
                        false,
                        "",
                        0,
                        false,
                        true,
                        resId = cur[0].resId,
                        className = "InlineText",
                        childIndex = cur[0].childIndex,
                        inScroll = cur[0].inScroll
                    ).also {
                        it.parent = n
                        it.hasHint = cur.any { c -> c.hasHint }
                    })
            } else out.addAll(cur)
            cur = ArrayList()
        }
        for (c in n.children) {
            if (!isPureText(c)) {
                flush(); out.add(c); continue
            }
            if (cur.isNotEmpty() && !isInline(cur.last(), c)) flush()
            cur.add(c)
        }
        flush()
        n.children.clear()
        n.children.addAll(out)
    }

    private fun shortClassName(cls: String): String = cls.substringAfterLast('.').ifEmpty { "View" }

    private fun nodeSegment(u: UiNode): String = buildString {
        append(shortClassName(u.className))
        if (u.resId.isNotEmpty()) {
            append('#').append(u.resId.substringAfter("id/", u.resId))
        }
        append('[').append(u.childIndex).append(']')
    }

    private fun collectRowLabels(
        root: UiNode,
        exclude: UiNode?,
        limit: Int = 10,
        nodeBudget: IntArray = intArrayOf(40),
        out: LinkedHashSet<String> = LinkedHashSet()
    ): LinkedHashSet<String> {
        if (out.size >= limit || nodeBudget[0]-- <= 0) return out
        if (root === exclude) return out
        if (root.label.isNotEmpty() && root.label != "?") {
            out.add(root.label)
            if (out.size >= limit) return out
        }
        for (c in root.children) {
            collectRowLabels(c, exclude, limit, nodeBudget, out)
            if (out.size >= limit || nodeBudget[0] <= 0) break
        }
        return out
    }

    private fun computeNodeFingerprintMeta(n: UiNode): NodeFingerprintMeta {
        val chain = ArrayList<UiNode>(16)
        var cur: UiNode? = n
        while (cur != null) {
            chain.add(cur)
            cur = cur.parent
        }
        chain.reverse()

        var scrollAncestorIdx = -1
        for (i in chain.lastIndex - 1 downTo 0) {
            val anc = chain[i]
            if (anc.rawScrollable || anc.type == "Scroll" || anc.scroll.isNotEmpty()) {
                scrollAncestorIdx = i
                break
            }
        }

        if (scrollAncestorIdx < 0) {
            val path = chain.joinToString("/") { nodeSegment(it) }
            return NodeFingerprintMeta(treePath = path, scrollContainerId = "", rowKey = "")
        }

        val scrollNode = chain[scrollAncestorIdx]
        val scrollContainerId = scrollNode.resId.ifEmpty {
            chain.subList(0, scrollAncestorIdx + 1).joinToString("/") { nodeSegment(it) }
        }

        var rowRootIdx = -1
        var rowKey = ""
        val excludeNode = if (n.interactive) n else null
        for (k in chain.lastIndex - 1 downTo scrollAncestorIdx + 1) {
            val labels = collectRowLabels(chain[k], excludeNode, limit = 10)
            if (labels.size > 8) break
            if (labels.isNotEmpty()) {
                rowRootIdx = k
                rowKey = labels.take(4).joinToString("|")
                break
            }
        }

        val pathStartIdx = when {
            rowRootIdx >= 0 -> rowRootIdx + 1
            scrollAncestorIdx + 1 < chain.size -> scrollAncestorIdx + 1
            else -> chain.lastIndex
        }
        val relPath = chain.subList(pathStartIdx, chain.size).joinToString("/") { nodeSegment(it) }
        return NodeFingerprintMeta(
            treePath = relPath, scrollContainerId = scrollContainerId, rowKey = rowKey
        )
    }

    private fun extractElements(
        root: UiNode, w: Int, h: Int, minPx: Int, cutLongTxt: Boolean
    ): List<LayoutEl> {
        if (w <= 0 || h <= 0) return emptyList()

        groupInlineText(root, cutLongTxt)
        val all = ArrayList<UiNode>()
        fun flatten(n: UiNode) {
            n.order = all.size
            n.scroll = effScroll(n, w, h)
            all.add(n)
            for (c in n.children) flatten(c)
        }
        flatten(root)

        val screenArea = w.toLong() * h
        val cands = ArrayList<Cand>()
        fun visit(n: UiNode, covered: Boolean) {
            if (n.absorbed) return
            var cc = covered
            if (!covered) {
                decide(n, screenArea, minPx, cutLongTxt)?.let {
                    cands.add(it)
                    if (it.coversChildren) cc = true
                }
            }
            for (c in n.children) visit(c, cc)
        }
        visit(root, false)

        val overlays = HashSet<UiNode>()
        for (c in cands) {
            if (c.label != "?" || !c.node.interactive) continue
            val inside = cands.count { o ->
                o !== c && o.label != "?" && !isRelated(
                    o.node, c.node
                ) && c.node.rect.contains(o.node.rect)
            }
            if (inside >= 2) overlays.add(c.node)
        }
        cands.removeAll { it.node in overlays }

        val blockers = all.filter {
            !it.invisible && it.interactive && it.area <= screenArea * 0.7 && it !in overlays
        }
        val nonInteractiveBlockers = blockers.filter {
            !it.editable && (it.label.isNotEmpty() || it.children.isNotEmpty() || it.hidden.isNotEmpty())
        }
        val emptyEditNodes = all.filter {
            it.editable && !it.invisible && it.label.isEmpty()
        }

        val out = ArrayList<LayoutEl>()
        for (c in cands) {
            val n = c.node
            val vis = visibleRect(n.rect, w, h)
            val isOut = vis == null
            val targetRect = vis ?: n.rect
            var isHidden = false

            val point: Pair<Int, Int> = if (isOut) {
                if (n.invisible) continue
                targetRect.centerX() to targetRect.centerY()
            } else if (n.invisible) {
                // 屏幕内 !isVisibleToUser 节点：若是重叠在空输入框下的占位文本则保留为可见；若被遮挡则标为 hidden；其余（View.INVISIBLE）丢弃
                val isPlaceholderUnderEdit =
                    !n.interactive && c.label.isNotEmpty() && emptyEditNodes.any {
                        !isRelated(
                            it, n
                        ) && Rect.intersects(it.rect, vis)
                    }
                if (isPlaceholderUnderEdit) {
                    vis.centerX() to vis.centerY()
                } else {
                    val bl = blockers.filter {
                        it.order > n.order && !isRelated(it, n) && Rect.intersects(it.rect, vis)
                    }
                    if (bl.isNotEmpty() && pickPoint(vis, bl) == null) {
                        isHidden = true
                        vis.centerX() to vis.centerY()
                    } else {
                        continue
                    }
                }
            } else if (n.interactive) {
                val bl = blockers.filter {
                    it.order > n.order && !isRelated(it, n) && Rect.intersects(it.rect, vis)
                }
                pickPoint(vis, bl) ?: run {
                    isHidden = true
                    vis.centerX() to vis.centerY()
                }
            } else {
                val bl = nonInteractiveBlockers.filter {
                    it.order > n.order && !isRelated(it, n) && Rect.intersects(it.rect, vis)
                }
                if (pickPoint(vis, bl) == null) isHidden = true
                vis.centerX() to vis.centerY()
            }

            val meta = computeNodeFingerprintMeta(n)
            out.add(
                LayoutEl(
                    typeOf(n),
                    c.label,
                    flagsOf(n),
                    n.idHint,
                    point.first,
                    point.second,
                    targetRect,
                    n.interactive,
                    isOut = isOut,
                    isHidden = isHidden,
                    resId = n.resId,
                    className = n.className,
                    treePath = meta.treePath,
                    inScroll = n.inScroll || meta.scrollContainerId.isNotEmpty(),
                    scrollContainerId = meta.scrollContainerId,
                    rowKey = meta.rowKey
                )
            )
        }
        val merged = mergeDuplicates(out)
        for (el in merged) {
            val extra = when {
                el.isOut -> "out"
                el.isHidden -> "hidden"
                else -> ""
            }
            if (extra.isNotEmpty()) {
                el.flags = if (el.flags.isEmpty()) extra else "${el.flags},$extra"
            }
        }
        return merged
    }

    private fun isPlaceholderText(s: String): Boolean =
        s.isNotEmpty() && s.length <= 30 && PLACEHOLDER_RE.containsMatchIn(s.trim())

    private fun isPseudoEditSignal(
        idHint: String, label: String, hasHintOnly: Boolean, rect: Rect, minPx: Int
    ): Boolean {
        if (idHint.isNotEmpty() && BTN_ID_RE.containsMatchIn(idHint)) return false
        if (hasHintOnly) return true
        if (idHint.isNotEmpty() && EDIT_ID_RE.containsMatchIn(idHint)) return true
        return rect.width() >= rect.height() * 2.0 && rect.height() <= minPx * 10 && isPlaceholderText(
            label
        )
    }

    private fun hasDescendantHint(n: UiNode): Boolean =
        n.children.any { !it.interactive && (it.hasHint || hasDescendantHint(it)) }

    private fun tryPromotePseudoEdit(n: UiNode, label: String, childHasHint: Boolean, minPx: Int) {
        if (n.editable || !n.enabled || !n.clickable || n.checkState != 0 || n.fromEditCls) return
        if (n.type != "Text" && n.type != "View") return
        if (isPseudoEditSignal(n.idHint, label, childHasHint, n.rect, minPx)) {
            n.editable = true
            n.emptyInput = childHasHint || isPlaceholderText(label)
        }
    }

    private fun decide(
        n: UiNode, screenArea: Long, minPx: Int, cutLongTxt: Boolean
    ): Cand? {
        if (n.rect.width() <= 0 || n.rect.height() <= 0) return null
        val own = n.label

        // 尺寸小到无法被看清的节点
        val tiny = if (n.interactive) n.rect.width() < minPx || n.rect.height() < minPx
        else n.rect.height() < minPx || (n.rect.width() < minPx && own.length > 1)
        if (tiny && n.scroll.isEmpty()) return null

        // 可交互节点
        if (n.interactive) {
            if (n.hasInteractiveDesc) {
                if (own.isNotEmpty()) {
                    tryPromotePseudoEdit(n, own, n.hasHint, minPx)
                    return Cand(n, own, false)
                }
                if (n.hidden.isNotEmpty()) {
                    val hiddenLabel = cutText(n.hidden, MAX_INTERACTIVE, cutLongTxt)
                    tryPromotePseudoEdit(n, hiddenLabel, n.hasHint, minPx)
                    return Cand(n, hiddenLabel, false)
                }
                if (n.editable) {
                    val fallback = n.roleDesc.ifEmpty {
                        if (n.idHint.isNotEmpty()) "#${n.idHint}" else "?"
                    }
                    return Cand(n, fallback, false)
                }
                // 混合可点击容器（如整行可点击且内含标题 + Switch/子按钮）：收集直属非交互分支文字并吸收，避免丢掉整行 [Btn] 或搜索栏 [Edit]
                if (n.area <= screenArea * 0.7) {
                    val parts = ArrayList<String>()
                    val absorbedNodes = ArrayList<UiNode>()
                    var childHasHint = n.hasHint
                    fun collectNonInteractive(x: UiNode) {
                        for (c in x.children) {
                            if (c.interactive || c.scroll.isNotEmpty()) continue
                            if (c.hasHint) childHasHint = true
                            if (c.label.isNotEmpty() && c.type != "Img") {
                                parts.add(cutText(c.label, 40, cutLongTxt))
                                if (!c.hasInteractiveDesc) absorbedNodes.add(c)
                            }
                            collectNonInteractive(c)
                        }
                    }
                    collectNonInteractive(n)
                    if (parts.isNotEmpty()) {
                        val merged = joinParts(dedupeParts(parts), MAX_INTERACTIVE, cutLongTxt)
                        if (merged.isNotEmpty()) {
                            absorbedNodes.forEach { it.absorbed = true }
                            tryPromotePseudoEdit(n, merged, childHasHint, minPx)
                            return Cand(n, merged, false)
                        }
                    }
                }
                return null
            }

            // 防止全屏空白根容器（如点空白收起键盘的根 View）把整屏文案合并成巨型 [Btn]
            if (n.type == "View" && !n.editable && n.area > screenArea * 0.75 && own.isEmpty()) {
                return null
            }

            val parts = ArrayList<String>()
            descendantTexts(
                n, parts, limit = if (cutLongTxt) 8 else Int.MAX_VALUE, cutLongTxt = cutLongTxt
            )
            if (n.hidden.isNotEmpty()) parts.add(cutText(n.hidden, 40, cutLongTxt))
            val merged = joinParts(
                dedupeParts((if (own.isNotEmpty()) listOf(own) else emptyList()) + parts),
                MAX_INTERACTIVE,
                cutLongTxt
            )
            tryPromotePseudoEdit(n, merged, n.hasHint || hasDescendantHint(n), minPx)
            val label = merged.ifEmpty {
                n.roleDesc.ifEmpty { if (n.idHint.isNotEmpty()) "#${n.idHint}" else "?" }
            }
            return Cand(n, label, true)
        }

        // 可滚动容器
        if (n.scroll.isNotEmpty()) {
            val label = own.ifEmpty { if (n.idHint.isNotEmpty()) "#${n.idHint}" else "" }
            return Cand(n, label, false)
        }

        // 已勾选的节点
        val small = n.area <= screenArea / 4
        if ((n.selected || n.checkState == 2) && small) {
            if (own.isNotEmpty()) return Cand(n, own, !n.hasInteractiveDesc)
            if (!n.hasInteractiveDesc) {
                val parts = ArrayList<String>()
                descendantTexts(
                    n, parts, limit = if (cutLongTxt) 8 else Int.MAX_VALUE, cutLongTxt = cutLongTxt
                )
                if (parts.isNotEmpty()) return Cand(
                    n, joinParts(dedupeParts(parts), MAX_TEXT, cutLongTxt), true
                )
            }
            return null
        }

        // 普通带文字节点
        if (own.isNotEmpty()) return Cand(n, own, !n.hasInteractiveDesc)
        return null
    }

    /** 收集子孙文字，有文字时丢弃图片类子节点的描述，避免"图片说明"混进标题 */
    private fun descendantTexts(
        n: UiNode, out: MutableList<String>, limit: Int = 8, cutLongTxt: Boolean = true
    ) {
        val txt = ArrayList<String>()
        val img = ArrayList<String>()
        fun walk(x: UiNode) {
            for (c in x.children) {
                if (txt.size >= limit) return
                if (c.label.isNotEmpty()) {
                    (if (c.type == "Img") img else txt).add(cutText(c.label, 40, cutLongTxt))
                }
                walk(c)
            }
        }
        walk(n)
        out.addAll(if (txt.isNotEmpty()) txt else img)
    }

    private fun typeOf(n: UiNode) = when {
        n.editable -> "Edit"
        n.scroll.isNotEmpty() -> "Scroll"
        n.clickable && n.checkState == 0 && n.type in setOf("View", "Text", "Img") -> "Btn"
        else -> n.type
    }

    private fun flagsOf(n: UiNode): String {
        val f = ArrayList<String>(3)
        if (n.selected) f.add("sel")
        when (n.checkState) {
            2 -> f.add("✓"); 1 -> f.add("☐")
        }
        if (!n.enabled) f.add("off")
        if (n.editable) {
            f.add("edit"); if (n.emptyInput) f.add("empty")
        }
        if (n.scroll.isNotEmpty()) f.add(n.scroll)
        return f.joinToString(",")
    }

    private fun visibleRect(r: Rect, w: Int, h: Int): Rect? {
        val v = Rect(r)
        if (!v.intersect(0, 0, w, h)) return null
        return if (v.width() >= 4 && v.height() >= 4) v else null
    }

    private fun isAncestor(a: UiNode, b: UiNode): Boolean {
        var p = b.parent
        while (p != null) {
            if (p === a) return true; p = p.parent
        }
        return false
    }

    private fun isRelated(a: UiNode, b: UiNode) = isAncestor(a, b) || isAncestor(b, a)

    /** 先试中心，再试网格点，返回第一个没被遮挡的点 */
    private fun pickPoint(v: Rect, blockers: List<UiNode>): Pair<Int, Int>? {
        for (fy in GRID) for (fx in GRID) {
            val x = (v.left + v.width() * fx).toInt()
            val y = (v.top + v.height() * fy).toInt()
            if (blockers.none { it.rect.contains(x, y) }) return x to y
        }
        return null
    }

    private fun area(r: Rect) = r.width().toLong() * r.height()

    private fun interArea(a: Rect, b: Rect): Long {
        val iw = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val ih = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return if (iw > 0 && ih > 0) iw.toLong() * ih else 0L
    }

    private fun sameThing(a: LayoutEl, b: LayoutEl): Boolean {
        if (a.type == "Scroll" || b.type == "Scroll") return false
        val inter = interArea(a.rect, b.rect)
        if (inter == 0L) return false
        val aa = area(a.rect);
        val ba = area(b.rect)
        val iou = inter.toDouble() / (aa + ba - inter)
        if (iou >= 0.8) return true
        val aq = a.label == "?";
        val bq = b.label == "?"
        if (aq || bq) return iou >= 0.6
        val minA = minOf(aa, ba).coerceAtLeast(1)
        return inter.toDouble() / minA >= 0.6 && (containsTokens(
            tokens(a.label), tokens(b.label)
        ) || containsTokens(
            tokens(b.label), tokens(a.label)
        ))
    }

    private fun typeRank(t: String) = when (t) {
        "Edit" -> 5
        "Check", "Switch" -> 4
        "Btn" -> 3
        "Scroll" -> 2
        "Img" -> 1
        else -> 0
    }

    private fun mergeInto(prev: LayoutEl, e: LayoutEl) {
        prev.label = when {
            e.label.isEmpty() || e.label == "?" -> prev.label
            prev.label.isEmpty() || prev.label == "?" -> e.label
            else -> {
                val tp = tokens(prev.label);
                val te = tokens(e.label)
                when {
                    containsTokens(tp, te) -> prev.label
                    containsTokens(te, tp) -> e.label
                    else -> prev.label + "/" + e.label
                }
            }
        }
        // 两者一个可点一个不可点时，采用可点那个的坐标与指纹上下文
        if (e.interactive && !prev.interactive) {
            prev.px = e.px; prev.py = e.py; prev.interactive = true
            if (e.resId.isNotEmpty()) prev.resId = e.resId
            if (e.className.isNotEmpty()) prev.className = e.className
            if (e.treePath.isNotEmpty()) prev.treePath = e.treePath
        }
        prev.isOut = prev.isOut && e.isOut
        prev.isHidden = prev.isHidden && e.isHidden
        if (prev.flags.isEmpty()) prev.flags = e.flags
        if (prev.idHint.isEmpty()) prev.idHint = e.idHint
        if (prev.resId.isEmpty() && e.resId.isNotEmpty()) prev.resId = e.resId
        if (prev.className.isEmpty() && e.className.isNotEmpty()) prev.className = e.className
        if (prev.treePath.isEmpty() && e.treePath.isNotEmpty()) prev.treePath = e.treePath
        if (prev.rowKey.isEmpty() && e.rowKey.isNotEmpty()) prev.rowKey = e.rowKey
        if (prev.scrollContainerId.isEmpty() && e.scrollContainerId.isNotEmpty()) {
            prev.scrollContainerId = e.scrollContainerId
            prev.inScroll = e.inScroll
        }
        if (typeRank(e.type) > typeRank(prev.type)) {
            prev.type = e.type
            if (e.type == "Edit" && "edit" !in prev.flags && e.flags.isNotEmpty()) {
                prev.flags = if (prev.flags.isEmpty()) e.flags else "${prev.flags},${e.flags}"
            }
        }
    }

    private fun mergeDuplicates(list: List<LayoutEl>): List<LayoutEl> {
        val merged = ArrayList<LayoutEl>()
        for (e in list) {
            val prev = merged.takeLast(12).lastOrNull { sameThing(it, e) }
            if (prev == null) merged.add(e) else mergeInto(prev, e)
        }
        return merged
    }

    private fun render(e: LayoutEl, w: Int, h: Int) = buildString {
        val x = (e.px * 999L / w).toInt().coerceIn(0, 999)
        val y = (e.py * 999L / h).toInt().coerceIn(0, 999)
        if (e.type != "View" && e.type != "Text") append('[').append(e.type).append(']')
        append(e.label)
        if (e.flags.isNotEmpty()) append(" {").append(e.flags).append('}')
        append(" (").append(x).append(',').append(y).append(')')
    }

    /** 判断无障碍获取的内容是否是空壳 */
    private fun checkAccessibilityReadable(
        elements: List<LayoutEl>, w: Int, h: Int
    ): Boolean {
        val screenArea = w.toLong() * h
        return elements.any { e ->
            if (e.isOut || e.isHidden || e.label.isBlank() || e.label == "?") return@any false

            val normY = (e.rect.top + e.rect.bottom) / 2 * 999L / h
            if (normY !in 131..869) return@any false

            // 面积大，文字少，说明是空壳
            val textLen = e.label.count { !it.isWhitespace() }
            area(e.rect) <= screenArea * 0.1 || area(e.rect) / textLen <= screenArea / 30
        }
    }

    private var isViewAdded = false
    override fun onServiceConnected() {
        super.onServiceConnected()
        // 使划卡时服务能被清理
        try {
            val intent = Intent(this, FloatingWindowService::class.java)
            startService(intent)
        } catch (_: Exception) {
        }
        isRunning = true
        // 成为屏幕阅读器，防止某些应用不提供节点
        val info = serviceInfo
        info.feedbackType =
            AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags =
            info.flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY
        serviceInfo = info
        setupKeyboardListener()
    }

    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var wasKeyboardShowing = false
    private fun setupKeyboardListener() {
        if (!overlayInitialized || layoutListener != null) return
        layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            val insets = ViewCompat.getRootWindowInsets(mFloatingView)
            val isKeyboardShowing = insets?.isVisible(WindowInsetsCompat.Type.ime()) ?: false
            if (wasKeyboardShowing && !isKeyboardShowing && isWindowFocusable) {
                mFloatingView.clearFocus()
            }
            wasKeyboardShowing = isKeyboardShowing
        }
        mFloatingView.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
    }
}
