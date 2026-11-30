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
import com.xjyzs.operator.utils.LayoutResp
import com.xjyzs.operator.utils.MyLifecycleOwner
import com.xjyzs.operator.utils.NotificationUtils
import com.xjyzs.operator.utils.data.ChatRepository
import com.xjyzs.operator.utils.data.DisplayMetricsStore.height
import com.xjyzs.operator.utils.data.DisplayMetricsStore.width
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.execute.CPUFreq
import com.xjyzs.operator.utils.execute.ensureAppsInit
import com.xjyzs.operator.utils.execute.getAppName
import com.xjyzs.operator.utils.execute.screenshot
import com.xjyzs.operator.utils.ui.FloatingOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess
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
            val normalizedNames = appNames
                .map { WS.replace(it, " ").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedByDescending { it.length }

            val items = texts.orEmpty()
                .mapNotNull { it?.toString() }
                .map { WS.replace(it, " ").trim() }
                .filter { it.isNotEmpty() }
                .toMutableList()

            while (items.size > 1 && normalizedNames.any { items.last().equals(it, ignoreCase = true) }) {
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
        fun getLayout(
            displayId: Int? = null,
            currentAppPackageName: String,
            cutLongTxt: Boolean = true
        ): LayoutResp {
            if (SharedState.isIgnoreAppLayout(currentAppPackageName)) return LayoutResp("", false)
            val service = instance ?: return LayoutResp("", false)
            return service.captureLayout(displayId, cutLongTxt)
        }

        fun performAutoInput(text: String, displayId: Int = 0): Boolean {
            return instance?.performAutoInput(text, displayId) ?: false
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

    fun performAutoInput(text: String, targetDisplayId: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }

        // Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val inputMethod = this.inputMethod
                val inputConnection = inputMethod?.currentInputConnection
                if (inputConnection != null) {
                    inputConnection.commitText(text, 1, null)
                    return true
                }
            } catch (_: Exception) {
            }
        }

        // 其他情况
        val displays = windowsOnAllDisplays
        val virtualWindows = displays.get(targetDisplayId)
        if (virtualWindows.isNullOrEmpty()) {
            return false
        }

        var targetNode: AccessibilityNodeInfo? = null
        for (window in virtualWindows) {
            val rootNode = window.root ?: continue
            targetNode = findFocusedNodeManually(rootNode)
            rootNode.recycle()

            if (targetNode != null) {
                break
            }
        }

        return try {
            val arguments = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var success =
                targetNode?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) ?: false
            if (!success) success = performPasteFallback(this, text, targetDisplayId)
            success
        } catch (_: Exception) {
            performPasteFallback(this, text, targetDisplayId)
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
        context: Context,
        text: String,
        targetDisplayId: Int
    ): Boolean {
        AgentController.setToolResult("已尝试输入,请根据屏幕确认输入成功")
        val clipboard =
            context.getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return false

        // 备份当前剪贴板
        val previousClip = clipboard.primaryClip

        val clip = ClipData.newPlainText("paste", text)
        clipboard.setPrimaryClip(clip)
        InputControlUtils.pasteShortcut(targetDisplayId)

        // 还原剪贴板
        if (previousClip != null) {
            clipboard.setPrimaryClip(previousClip)
        }

        return true
    }

    private val showFloatingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == "ACTION_KILL_SELF") {
                cleanup()
                stopForeground(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    disableSelf()
                } else {
                    stopSelf()
                }
                killProcess(myPid())
                exitProcess(0)
            }
            ensureOverlayInitialized()
            if (!overlayInitialized) return
            when (action) {
                "ACTION_SHOW_FLOATING" -> mFloatingView.visibility = View.VISIBLE
                "ACTION_HIDE_FLOATING" -> mFloatingView.visibility = View.GONE
                "ACTION_ENABLE_TOUCH_THROUGH" -> {
                    layoutParams.flags =
                        FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_NO_LIMITS
                    if (isViewAdded) {
                        try {
                            mWindowManager.updateViewLayout(mFloatingView, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                }

                "ACTION_DISABLE_TOUCH_THROUGH" -> {
                    layoutParams.flags =
                        FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_NO_LIMITS
                    if (isViewAdded) {
                        try {
                            mWindowManager.updateViewLayout(mFloatingView, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                }

                "ACTION_UPDATE_FLOATING_STATE" -> {
                    val enabled = intent.getBooleanExtra("enabled", true)
                    if (enabled) {
                        if (!isViewAdded) {
                            try {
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
        CPUFreq.destroy()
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
        stopForeground(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            disableSelf()
        } else {
            stopSelf()
        }
        killProcess(myPid())
        exitProcess(0)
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
            appInfo.loadLabel(pm).toString().trim().takeIf { it.isNotEmpty() }?.let { names.add(it) }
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

    fun captureLayout(displayId: Int? = null, cutLongTxt: Boolean = true): LayoutResp {
        val rootNode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val targetId = displayId ?: 0
            val displayWindows = windowsOnAllDisplays.get(targetId) ?: emptyList()
            val appWindow =
                displayWindows.find { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                    ?: displayWindows.firstOrNull { it.root != null }
            appWindow?.root ?: if (targetId == 0) rootInActiveWindow else null
        } else {
            rootInActiveWindow
        } ?: return LayoutResp(
            JSONObject().apply {
                put("error", getString(R.string.cannot_get_screen_layout))
            }.toString(), false
        )

        val tree = buildTree(rootNode, null, 0, BuildCtx(MAX_NODES, cutLongTxt), isRoot = true)
            ?: return LayoutResp("", false)

        val minPx = (4 * resources.displayMetrics.density).toInt().coerceAtLeast(3)
        val elements = extractElements(tree, width, height, minPx, cutLongTxt)

        val sb = StringBuilder()
        for (e in elements) sb.appendLine(render(e, width, height))
        return LayoutResp(
            sb.toString().trimEnd(),
            checkAccessibilityReadable(elements, width, height)
        )
    }

    private val MAX_DEPTH = 50
    private val MAX_NODES = 1500
    private val MAX_INTERACTIVE = 100
    private val MAX_TEXT = 200
    private val CURRENCY = "¥￥\$€£₩"
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val OBFUSCATED_ID = Regex("^(?:[a-z]{1,2}|[a-z]?\\d+[a-z]?\\d*)$")
    private val GRID = doubleArrayOf(0.5, 0.25, 0.75, 0.1, 0.9)

    private class BuildCtx(var left: Int, val cutLongTxt: Boolean)

    private class UiNode(
        val rect: Rect,
        val type: String,
        val label: String,
        val idHint: String,
        val clickable: Boolean,
        val editable: Boolean,
        val emptyInput: Boolean,
        var scroll: String,
        val checkState: Int,
        val selected: Boolean,
        val enabled: Boolean,
        var hidden: String = ""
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
        var px: Int,
        var py: Int,
        val rect: Rect,
        var interactive: Boolean
    )

    private fun buildTree(
        node: AccessibilityNodeInfo,
        parent: UiNode?,
        depth: Int,
        ctx: BuildCtx,
        isRoot: Boolean = false
    ): UiNode? {
        if (!isRoot && !node.isVisibleToUser) return null
        if (depth > MAX_DEPTH || ctx.left <= 0) return null
        ctx.left--

        val rect = Rect().also { node.getBoundsInScreen(it) }
        val editable = node.isEditable
        val u = UiNode(
            rect = rect,
            type = shortType(node.className?.toString().orEmpty()),
            label = ownLabel(node, ctx.cutLongTxt),
            idHint = idHint(node),
            clickable = node.isClickable || node.isCheckable,
            editable = editable,
            emptyInput = editable && node.text.isNullOrEmpty(),
            scroll = scrollDirs(node),
            checkState = if (!node.isCheckable) 0 else if (node.isChecked) 2 else 1,
            selected = node.isSelected,
            enabled = node.isEnabled
        )
        u.parent = parent

        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (!c.isVisibleToUser) {
                    // 不可见子树不输出，但可为无标签的可交互父节点提供文字
                    if (u.interactive && u.label.isEmpty() && (!ctx.cutLongTxt || u.hidden.length < 100)) {
                        u.hidden = (u.hidden + " " + harvestLabel(c, cutLongTxt = ctx.cutLongTxt)).trim()
                    }
                } else {
                    buildTree(c, u, depth + 1, ctx)?.let { u.children.add(it) }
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
        cls.contains("EditText") -> "Edit"
        cls.contains("Button") -> "Btn"
        cls.contains("ImageView") -> "Img"
        cls.contains("CheckBox") -> "Check"
        cls.contains("Switch") || cls.contains("Toggle") -> "Switch"
        cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView") || cls.contains(
            "ViewPager"
        ) -> "Scroll"

        cls.contains("TextView") -> "Text"
        else -> "View"
    }

    private fun cut(s: String, max: Int, cutLongTxt: Boolean) = cutText(s, max, cutLongTxt)

    /** 清洗文本：折叠空白、压缩括号内空格、截断；只去掉 Unicode 私有区字符和 base64 */
    private fun clean(s: CharSequence?, max: Int, cutLongTxt: Boolean): String =
        cleanText(s, max, cutLongTxt)

    private fun ownLabel(n: AccessibilityNodeInfo, cutLongTxt: Boolean): String {
        if (n.isPassword) return if (n.text.isNullOrEmpty()) "" else "••••"
        val interactive = n.isClickable || n.isCheckable || n.isEditable
        val max = if (interactive) MAX_INTERACTIVE else MAX_TEXT

        val c = ArrayList<CharSequence?>(10)
        c.add(n.text)
        c.add(n.contentDescription)
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                val method = n.javaClass.getMethod("getSupplementalDescription")
                c.add(method.invoke(n) as? CharSequence)
            } catch (_: Exception) {
            }
        }
        n.extras?.let { extras ->
            c.add(extras.getCharSequence("androidx.view.accessibility.AccessibilityNodeInfoCompat.SUPPLEMENTAL_DESCRIPTION_KEY"))
            c.add(extras.getCharSequence("AccessibilityNodeInfo.roleDescription"))
        }

        if (Build.VERSION.SDK_INT >= 26) c.add(n.hintText)
        if (Build.VERSION.SDK_INT >= 28) {
            c.add(n.tooltipText); c.add(n.paneTitle)
        }
        if (Build.VERSION.SDK_INT >= 30) c.add(n.stateDescription)
        if (Build.VERSION.SDK_INT >= 34) c.add(n.containerTitle)

        for (x in c) clean(x, max, cutLongTxt).let { if (it.isNotEmpty()) return it }
        if (interactive) {
            val lb = try {
                n.labeledBy
            } catch (_: Exception) {
                null
            }
            if (lb != null) {
                try {
                    val lbLabel = ownLabel(lb, cutLongTxt)
                    if (lbLabel.isNotEmpty()) return cut(lbLabel, max, cutLongTxt)
                } finally {
                    recycleCompat(lb)
                }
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
    private fun idHint(n: AccessibilityNodeInfo): String {
        val id = n.viewIdResourceName?.substringAfter("id/", "") ?: return ""
        return if (id.length >= 3 && !OBFUSCATED_ID.matches(id)) id else ""
    }

    /** 箭头滚动标识 */
    private fun scrollDirs(n: AccessibilityNodeInfo): String {
        if (!n.isScrollable) return ""
        val a = n.actionList
        val sb = StringBuilder()
        if (Build.VERSION.SDK_INT >= 23) {
            if (a.contains(AccessibilityAction.ACTION_SCROLL_UP)) sb.append('↑')
            if (a.contains(AccessibilityAction.ACTION_SCROLL_DOWN)) sb.append('↓')
            if (a.contains(AccessibilityAction.ACTION_SCROLL_LEFT)) sb.append('←')
            if (a.contains(AccessibilityAction.ACTION_SCROLL_RIGHT)) sb.append('→')
        }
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
        return cut(sb.toString(), max, cutLongTxt)
    }

    private fun isPureText(n: UiNode) =
        n.label.isNotEmpty() && n.children.isEmpty() && !n.interactive && n.scroll.isEmpty() && !n.selected && n.checkState == 0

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
                        false,
                        false,
                        false,
                        "",
                        0,
                        false,
                        true
                    ).also { it.parent = n })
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

    private fun extractElements(
        root: UiNode,
        w: Int,
        h: Int,
        minPx: Int,
        cutLongTxt: Boolean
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
            var cc = covered
            if (!covered) {
                decide(n, w, h, screenArea, minPx, cutLongTxt)?.let {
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

        val blockers =
            all.filter { it.interactive && it.area <= screenArea * 0.7 && it !in overlays }

        val out = ArrayList<LayoutEl>()
        for (c in cands) {
            val n = c.node
            val vis = visibleRect(n.rect, w, h) ?: continue
            val point: Pair<Int, Int> = if (n.interactive) {
                val bl = blockers.filter {
                    it.order > n.order && !isRelated(it, n) && Rect.intersects(it.rect, vis)
                }
                pickPoint(vis, bl) ?: continue
            } else {
                vis.centerX() to vis.centerY()
            }

            out.add(
                LayoutEl(
                    typeOf(n), c.label, flagsOf(n), point.first, point.second, vis, n.interactive
                )
            )
        }
        return mergeDuplicates(out)
    }

    private fun decide(
        n: UiNode,
        w: Int,
        h: Int,
        screenArea: Long,
        minPx: Int,
        cutLongTxt: Boolean
    ): Cand? {
        if (visibleRect(n.rect, w, h) == null) return null
        val own = n.label

        // 尺寸小到无法被看清的节点
        val tiny = if (n.interactive) n.rect.width() < minPx || n.rect.height() < minPx
        else n.rect.height() < minPx || (n.rect.width() < minPx && own.length > 1)
        if (tiny && n.scroll.isEmpty()) return null

        // 可交互节点
        if (n.interactive) {
            if (n.hasInteractiveDesc) {
                return if (own.isEmpty()) null else Cand(n, own, false)
            }
            val parts = ArrayList<String>()
            descendantTexts(n, parts, limit = if (cutLongTxt) 8 else Int.MAX_VALUE, cutLongTxt = cutLongTxt)
            if (n.hidden.isNotEmpty()) parts.add(cut(n.hidden, 40, cutLongTxt))
            val merged = joinParts(
                dedupeParts((if (own.isNotEmpty()) listOf(own) else emptyList()) + parts),
                MAX_INTERACTIVE,
                cutLongTxt
            )
            val label = merged.ifEmpty { if (n.idHint.isNotEmpty()) "#${n.idHint}" else "?" }
            return Cand(n, label, true)
        }

        // 可滚动容器
        if (n.scroll.isNotEmpty()) {
            return Cand(n, if (n.idHint.isNotEmpty()) "#${n.idHint}" else "", false)
        }

        // 已勾选的节点
        val small = n.area <= screenArea / 4
        if ((n.selected || n.checkState == 2) && small) {
            if (own.isNotEmpty()) return Cand(n, own, !n.hasInteractiveDesc)
            if (!n.hasInteractiveDesc) {
                val parts = ArrayList<String>()
                descendantTexts(n, parts, limit = if (cutLongTxt) 8 else Int.MAX_VALUE, cutLongTxt = cutLongTxt)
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
        n: UiNode,
        out: MutableList<String>,
        limit: Int = 8,
        cutLongTxt: Boolean = true
    ) {
        val txt = ArrayList<String>()
        val img = ArrayList<String>()
        fun walk(x: UiNode) {
            for (c in x.children) {
                if (txt.size >= limit) return
                if (c.label.isNotEmpty()) (if (c.type == "Img") img else txt).add(
                    cut(c.label, 40, cutLongTxt)
                )
                else walk(c)
            }
        }
        walk(n)
        out.addAll(if (txt.isNotEmpty()) txt else img)
    }

    private fun typeOf(n: UiNode) = when {
        n.editable -> "Edit"
        n.scroll.isNotEmpty() && !n.interactive -> "Scroll"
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
        // 两者一个可点一个不可点时，采用可点那个的坐标
        if (e.interactive && !prev.interactive) {
            prev.px = e.px; prev.py = e.py; prev.interactive = true
        }
        if (prev.flags.isEmpty()) prev.flags = e.flags
        if ((prev.type == "View" || prev.type == "Text") && e.type != "View" && e.type != "Text") prev.type =
            e.type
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
        elements: List<LayoutEl>,
        w: Int,
        h: Int
    ): Boolean {
        val screenArea = w.toLong() * h
        return elements.any { e ->
            if (e.label.isBlank() || e.label == "?") return@any false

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
