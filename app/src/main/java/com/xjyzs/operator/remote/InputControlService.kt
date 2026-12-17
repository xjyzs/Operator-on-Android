package com.xjyzs.operator.remote

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.input.InputManager
import android.media.ImageReader
import android.os.Build
import android.os.IBinder
import android.os.Looper.getMainLooper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ServiceManager
import android.os.SharedMemory
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.core.graphics.createBitmap
import com.xjyzs.operator.IInputControl
import com.xjyzs.operator.remote.utils.UidTrafficMonitor
import java.io.ByteArrayOutputStream
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.system.exitProcess

class InputControlService(
    private val systemContext: android.content.Context?
) : IInputControl.Stub() {
    companion object {
        private const val INJECT_MODE_WAIT_FOR_RESULT = 2
    }

    private val inputManagerInstance: Any = try {
        try {
            val globalClass = Class.forName("android.hardware.input.InputManagerGlobal")
            globalClass.getMethod("getInstance").invoke(null)
        } catch (_: ClassNotFoundException) {
            InputManager::class.java.getMethod("getInstance").invoke(null)
        }
    } catch (e: Exception) {
        throw RuntimeException("Failed to get InputManager instance via reflection", e)
    }

    private val vdController = VirtualDisplayController()

    @Volatile
    private var gestureDownTime = 0L

    @Volatile
    private var keepAliveThread: Thread? = null

    @Volatile
    private var keepAliveRunning = false
    private var width = 1080
    private var height = 1920
    private var densityDpi = 480
    private var userId = -1
    override fun ping() = true

    @Synchronized
    override fun downSync(x: Int, y: Int, displayId: Int) {
        gestureDownTime = SystemClock.uptimeMillis()
        injectMotion(MotionEvent.ACTION_DOWN, x, y, displayId, gestureDownTime)
    }

    @Synchronized
    override fun moveSync(x: Int, y: Int, displayId: Int) {
        if (gestureDownTime == 0L) gestureDownTime = SystemClock.uptimeMillis()
        injectMotion(MotionEvent.ACTION_MOVE, x, y, displayId, gestureDownTime)
    }

    @Synchronized
    override fun upSync(x: Int, y: Int, displayId: Int) {
        if (gestureDownTime == 0L) gestureDownTime = SystemClock.uptimeMillis()
        injectMotion(MotionEvent.ACTION_UP, x, y, displayId, gestureDownTime)
        gestureDownTime = 0L
    }

    @Synchronized
    override fun pressKey(keyCode: Int, displayId: Int) {
        val now = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(
            now,
            now,
            KeyEvent.ACTION_DOWN,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD
        )
        val upEvent = KeyEvent(
            now,
            SystemClock.uptimeMillis(),
            KeyEvent.ACTION_UP,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD
        )
        doInject(downEvent, displayId)
        doInject(upEvent, displayId)
    }

    @Synchronized
    override fun pressKeyCombo(keyCodes: IntArray, displayId: Int) {
        if (keyCodes.isEmpty()) return
        if (keyCodes.size == 1) {
            pressKey(keyCodes[0], displayId)
            return
        }
        val downTime = SystemClock.uptimeMillis()
        var metaState = 0
        val pressed = ArrayList<Int>(keyCodes.size)

        fun send(action: Int, code: Int, meta: Int) {
            val now = SystemClock.uptimeMillis()
            val e = KeyEvent(
                downTime,
                now,
                action,
                code,
                0,
                meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD
            )
            doInject(e, displayId)
        }

        for (code in keyCodes) {
            metaState = metaState or modifierMaskForKeyCode(code)
            send(KeyEvent.ACTION_DOWN, code, metaState)
            pressed += code
        }
        for (i in pressed.lastIndex downTo 0) {
            val code = pressed[i]
            metaState = metaState and modifierMaskForKeyCode(code).inv()
            send(KeyEvent.ACTION_UP, code, metaState)
        }
    }

    private fun modifierMaskForKeyCode(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_RIGHT_ON
        KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_RIGHT_ON
        KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        KeyEvent.KEYCODE_META_LEFT -> KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.META_META_ON or KeyEvent.META_META_RIGHT_ON
        KeyEvent.KEYCODE_SYM -> KeyEvent.META_SYM_ON
        KeyEvent.KEYCODE_FUNCTION -> KeyEvent.META_FUNCTION_ON
        else -> 0
    }

    private fun resolveClipboardService(): Pair<Any, String>? {
        val binder = ServiceManager.getService("clipboard") ?: return null
        val iClipboard = Class.forName("android.content.IClipboard\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return null
        val pkg = if (android.os.Process.myUid() == 0) "android" else "com.android.shell"
        return iClipboard to pkg
    }

    private fun fillClipboardArgs(
        parameterTypes: Array<Class<*>>,
        pkg: String,
        uid: Int,
        clipData: android.content.ClipData? = null
    ): Array<Any?> {
        val args = arrayOfNulls<Any>(parameterTypes.size)
        var firstStringUsed = false
        var firstIntUsed = false
        for (i in parameterTypes.indices) {
            when (parameterTypes[i]) {
                android.content.ClipData::class.java -> args[i] = clipData
                String::class.java -> {
                    if (!firstStringUsed) {
                        args[i] = pkg
                        firstStringUsed = true
                    }
                }

                Int::class.javaPrimitiveType -> {
                    if (!firstIntUsed) {
                        args[i] = uid
                        firstIntUsed = true
                    } else {
                        args[i] = 0
                    }
                }

                Boolean::class.javaPrimitiveType -> args[i] = false
            }
        }
        return args
    }

    override fun getClipboardText(): String? {
        return try {
            val (iClipboard, pkg) = resolveClipboardService() ?: return null
            val method = iClipboard.javaClass.methods.firstOrNull {
                it.name == "getPrimaryClip"
            } ?: return null
            val args = fillClipboardArgs(method.parameterTypes, pkg, getCurrentUserId())
            val clip = method.invoke(iClipboard, *args) as? android.content.ClipData ?: return ""
            if (clip.itemCount <= 0) return ""
            coerceClipItemText(clip.getItemAt(0))
        } catch (_: Exception) {
            null
        }
    }

    private fun coerceClipItemText(item: android.content.ClipData.Item): String {
        val ctx = systemContext
        return if (ctx != null) {
            item.coerceToText(ctx)?.toString() ?: ""
        } else {
            item.text?.toString() ?: ""
        }
    }

    override fun setClipboardText(text: String?) {
        try {
            val (iClipboard, pkg) = resolveClipboardService() ?: return
            val method = iClipboard.javaClass.methods.firstOrNull {
                it.name == "setPrimaryClip" && it.parameterTypes.firstOrNull() == android.content.ClipData::class.java
            } ?: return
            val clip = android.content.ClipData.newPlainText("text", text ?: "")
            val args = fillClipboardArgs(method.parameterTypes, pkg, getCurrentUserId(), clip)
            method.invoke(iClipboard, *args)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    override fun pasteShortcut(displayId: Int) {
        pressKeyCombo(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_A), displayId)
        pressKeyCombo(intArrayOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_V), displayId)
    }

    /**
     * 按执行键(回车/搜索/发送等)
     */
    override fun pressImeAction(displayId: Int) {
        pressKey(KeyEvent.KEYCODE_ENTER, displayId)
    }

    override fun createVirtualDisplay(
        surface: Surface, width: Int, height: Int, densityDpi: Int
    ): Int {
        this.width = width
        this.height = height
        this.densityDpi = densityDpi
        val displayId = vdController.create(surface, width, height, densityDpi)
        if (displayId > 0) {
            startKeepAlive(displayId)
        }
        return displayId
    }

    override fun setVirtualDisplaySurface(displayId: Int, surface: Surface) {
        vdController.setSurface(displayId, surface)
    }

    override fun releaseVirtualDisplay(displayId: Int) {
        stopKeepAlive()
        vdController.release(displayId)
    }

    override fun exit() {
        stopKeepAlive()
        vdController.releaseAll()
        android.os.Handler(getMainLooper()).postDelayed({ exitProcess(0) }, 200)
    }

    private fun startKeepAlive(displayId: Int) {
        stopKeepAlive()
        keepAliveRunning = true
        keepAliveThread = Thread {
            while (keepAliveRunning) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) pokePowerManager(
                        displayId
                    )
                    else injectHoverZero(displayId)
                    Thread.sleep(4000)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun stopKeepAlive() {
        keepAliveRunning = false
        keepAliveThread?.interrupt()
        keepAliveThread = null
    }

    private val powerService: Any? by lazy {
        try {
            val binder = ServiceManager.getService("power") ?: return@lazy null
            Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        } catch (_: Exception) {
            null
        }
    }

    private fun pokePowerManager(displayId: Int) {
        try {
            val pm = powerService ?: return
            val userActivityMethod =
                pm.javaClass.methods.firstOrNull { it.name == "userActivity" } ?: return
            userActivityMethod.isAccessible = true

            val now = SystemClock.uptimeMillis()
            if (userActivityMethod.parameterCount == 4) {
                // Android 14+：userActivity(displayId, eventTime, event, flags)
                // event = 0 (WINDOW_TOUCH), flags = 0
                userActivityMethod.invoke(pm, displayId, now, 0, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun injectHoverZero(displayId: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now,
            now,
            MotionEvent.ACTION_HOVER_MOVE,
            1,
            arrayOf(
                MotionEvent.PointerProperties()
                    .apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }),
            arrayOf(MotionEvent.PointerCoords().apply { x = 0f; y = 0f; pressure = 0f; size = 0f }),
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_MOUSE,
            0
        )
        try {
            doInject(event, displayId)
        } finally {
            event.recycle()
        }
    }

    private fun injectMotion(action: Int, x: Int, y: Int, displayId: Int, downTime: Long) {
        val event = buildMotionEvent(action, x.toFloat(), y.toFloat(), downTime)
        try {
            doInject(event, displayId)
        } finally {
            event.recycle()
        }
    }

    private fun buildMotionEvent(action: Int, x: Float, y: Float, downTime: Long): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(
            downTime,
            now,
            action,
            1,
            arrayOf(
                MotionEvent.PointerProperties()
                    .apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }),
            arrayOf(
                MotionEvent.PointerCoords()
                    .apply { this.x = x; this.y = y; pressure = 1f; size = 1f }),
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
    }

    private val injectInputEventMethod: Method? by lazy {
        inputManagerInstance.javaClass.methods.firstOrNull {
            it.name == "injectInputEvent" && it.parameterTypes.size == 2
        }?.apply { isAccessible = true }
    }

    private val setDisplayIdMethod: Method? by lazy {
        runCatching {
            InputEvent::class.java.getDeclaredMethod("setDisplayId", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }.getOrNull()
    }

    private val mDisplayIdField: Field? by lazy {
        runCatching {
            InputEvent::class.java.getDeclaredField("mDisplayId").apply { isAccessible = true }
        }.getOrNull()
    }

    private fun doInject(event: InputEvent, displayId: Int) {
        trySetDisplayId(event, displayId)
        val method = injectInputEventMethod ?: return
        runCatching { method.invoke(inputManagerInstance, event, INJECT_MODE_WAIT_FOR_RESULT) }
            .onFailure { it.printStackTrace() }
    }

    @SuppressLint("BlockedPrivateApi")
    private fun trySetDisplayId(event: InputEvent, displayId: Int) {
        val method = setDisplayIdMethod
        if (method != null && runCatching { method.invoke(event, displayId) }.isSuccess) return
        val field = mDisplayIdField ?: return
        runCatching { field.setInt(event, displayId) }
    }

    override fun moveAppToDisplay(packageName: String, displayId: Int) {
        try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val atmService = atmClass.getMethod("getService").invoke(null)
            val getTasksMethod = atmService.javaClass.methods.firstOrNull { it.name == "getTasks" }
                ?: throw NoSuchMethodException("未找到 getTasks 方法")

            val tasks = when (getTasksMethod.parameterCount) {
                4 -> getTasksMethod.invoke(atmService, 50, false, false, -1)
                3 -> getTasksMethod.invoke(atmService, 50, false, false)
                1 -> getTasksMethod.invoke(atmService, 50)
                else -> throw NoSuchMethodException("未知的 getTasks 参数个数: ${getTasksMethod.parameterCount}")
            } as? List<*> ?: return

            var targetTaskId = -1
            for (task in tasks) {
                if (task == null) continue
                val topActivityField = task.javaClass.getField("topActivity")
                val componentName = topActivityField.get(task) ?: continue

                val getPackageNameMethod = componentName.javaClass.getMethod("getPackageName")
                val pkgName = getPackageNameMethod.invoke(componentName) as String

                if (pkgName == packageName) {
                    val taskIdField = task.javaClass.getField("taskId")
                    targetTaskId = taskIdField.getInt(task)
                    break
                }
            }
            if (targetTaskId != -1) {
                try {
                    val moveMethod = atmService.javaClass.getMethod(
                        "moveRootTaskToDisplay",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    )
                    moveMethod.invoke(atmService, targetTaskId, displayId)
                } catch (_: Exception) {
                }
            }
            val intent = getLaunchIntentWithoutContext(packageName, getCurrentUserId())
            if (intent != null) {
                launchActivityInternal(intent, displayId, getCurrentUserId())
            }

        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun getLaunchIntentWithoutContext(
        packageName: String, userId: Int
    ): android.content.Intent? {
        try {
            // 直接获取系统的 package 服务
            val pmBinder = ServiceManager.getService("package")
            val pmService = Class.forName("android.content.pm.IPackageManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, pmBinder)

            // 反射获取底层查询方法
            val queryMethod = pmService.javaClass.methods.firstOrNull {
                it.name == "queryIntentActivities"
            } ?: throw NoSuchMethodException("未找到 queryIntentActivities 方法")

            // 构造需要解析的原生 Intent
            val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                `package` = packageName
            }

            val queryParams = queryMethod.parameterTypes
            val queryArgs = arrayOfNulls<Any>(queryParams.size)
            for (i in queryParams.indices) {
                val type = queryParams[i]
                when (type) {
                    android.content.Intent::class.java -> queryArgs[i] = launchIntent
                    String::class.java -> queryArgs[i] = null
                    Long::class.javaPrimitiveType -> queryArgs[i] = 0L
                    Int::class.javaPrimitiveType -> queryArgs[i] = userId
                }
            }

            // 执行查询并提取 ResolveInfo 列表
            val parceledListSlice = queryMethod.invoke(pmService, *queryArgs)
            val list = parceledListSlice?.javaClass?.getMethod("getList")
                ?.invoke(parceledListSlice) as? List<*>

            if (!list.isNullOrEmpty()) {
                val resolveInfo = list[0]
                val activityInfoField = resolveInfo!!.javaClass.getField("activityInfo")
                val activityInfo = activityInfoField.get(resolveInfo)

                val nameField = activityInfo.javaClass.getField("name")
                val activityClassName = nameField.get(activityInfo) as String

                val packageNameField = activityInfo.javaClass.getField("packageName")
                val actPkgName = packageNameField.get(activityInfo) as String

                return android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    setClassName(actPkgName, activityClassName)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    private fun launchActivityInternal(
        intent: android.content.Intent, displayId: Int, userId: Int
    ) {
        try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val atmService = atmClass.getMethod("getService").invoke(null)

            val opts = android.app.ActivityOptions.makeBasic().apply {
                launchDisplayId = displayId
            }
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or 0x00200000)
            var startActivityMethod = atmService.javaClass.methods.firstOrNull {
                it.name == "startActivityAsUser" && it.parameterTypes.size >= 10
            }
            var isAsUser = true

            if (startActivityMethod == null) {
                startActivityMethod = atmService.javaClass.methods.firstOrNull {
                    it.name == "startActivity" && it.parameterTypes.size >= 10
                } ?: throw NoSuchMethodException("未找到 startActivity(AsUser) 方法")
                isAsUser = false
            }

            val paramTypes = startActivityMethod.parameterTypes
            val args = arrayOfNulls<Any>(paramTypes.size)
            for (i in paramTypes.indices) {
                val type = paramTypes[i]
                when {
                    type == android.content.Intent::class.java -> args[i] = intent
                    type == android.os.Bundle::class.java -> args[i] = opts.toBundle()
                    type == String::class.java -> {
                        if (i == 1 || (i == 2 && paramTypes[1] != String::class.java)) {
                            args[i] = "com.android.shell"
                        } else {
                            args[i] = null
                        }
                    }

                    type == Int::class.javaPrimitiveType -> {
                        // 如果是 startActivityAsUser，签名最后的一个 int 就是 userId
                        if (isAsUser && i == paramTypes.size - 1) {
                            args[i] = userId
                        } else {
                            args[i] = 0 // 其他的如 requestCode 填 0 即可
                        }
                    }

                    else -> args[i] = null
                }
            }

            val res = startActivityMethod.invoke(atmService, *args)

        } catch (_: Exception) {
            try {
                val comp = intent.component?.flattenToString() ?: return
                val cmd = arrayOf(
                    "am",
                    "start",
                    "-n",
                    comp,
                    "--display",
                    displayId.toString(),
                    "--user",
                    userId.toString()
                )
                Runtime.getRuntime().exec(cmd)
            } catch (_: Exception) {
            }
        }
    }

    private fun getDisplayLogicalSize(displayId: Int): Pair<Int, Int>? {
        return try {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val dmgInstance = dmgClass.getMethod("getInstance").invoke(null)
            val displayInfo = dmgClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
                .invoke(dmgInstance, displayId) ?: return null
            val w = displayInfo.javaClass.getDeclaredField("logicalWidth").getInt(displayInfo)
            val h = displayInfo.javaClass.getDeclaredField("logicalHeight").getInt(displayInfo)
            if (w > 0 && h > 0) w to h else null
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveCaptureSize(displayId: Int): Pair<Int, Int> {
        getDisplayLogicalSize(displayId)?.let { return it }
        if (displayId > 0) {
            vdController.getSize(displayId)?.let { return it }
        }
        return width to height
    }

    @SuppressLint("BlockedPrivateApi")
    override fun captureScreen(displayId: Int): ParcelFileDescriptor? {
        return try {
            val (captureW, captureH) = resolveCaptureSize(displayId)
            val bitmap = captureLiveDisplay(displayId, captureW, captureH)
            val bos = ByteArrayOutputStream(1048576)
            val bytes: ByteArray?
            if (bitmap == null) return null
            bos.use { bos ->
                val originalWidth = bitmap.width
                val originalHeight = bitmap.height
                val targetWidth = (originalWidth * densityDpi / 720).coerceAtLeast(1)
                val targetHeight = (originalHeight * densityDpi / 720).coerceAtLeast(1)

                val softwareBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                bitmap.recycle()

                if (softwareBitmap == null) return null
                val scaledBitmap = createBitmap(targetWidth, targetHeight)

                val canvas = Canvas(scaledBitmap)
                val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                canvas.drawBitmap(
                    softwareBitmap, null, Rect(0, 0, targetWidth, targetHeight), scalePaint
                )
                softwareBitmap.recycle()
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 90, bos)
                scaledBitmap.recycle()
                bytes = bos.toByteArray()
            }
            if (bytes?.isEmpty() ?: true) return null

            val sharedMemory = SharedMemory.create("screenshot", bytes.size)
            val buffer = sharedMemory.mapReadWrite()
            buffer.put(bytes)
            SharedMemory.unmap(buffer)
            sharedMemory.setProtect(android.system.OsConstants.PROT_READ)
            val parcel = Parcel.obtain()
            val pfd: ParcelFileDescriptor? = try {
                sharedMemory.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                parcel.readFileDescriptor()
            } finally {
                parcel.recycle()
            }
            sharedMemory.close()
            pfd
        } catch (_: Exception) {
            null
        }
    }

    fun captureLiveDisplay(
        displayId: Int, width: Int, height: Int
    ): Bitmap? {
        val sdk = Build.VERSION.SDK_INT

        // Android 14 ~ 17 使用最新的 WMS 架构截屏
        if (sdk >= 34) return captureAndroid14Plus(displayId, width, height)
        if (sdk >= 30) return captureByLayerStackMirror(displayId, width, height)
        return captureAndroid10AndBelow(displayId, width, height)
    }

    /**
     * Android 14+ WMS 截图
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun captureAndroid14Plus(displayId: Int, width: Int, height: Int): Bitmap? {
        try {
            val windowBinder = ServiceManager.getService("window")
            val iWindowManagerStub = Class.forName("android.view.IWindowManager\$Stub")
            val asInterfaceMethod =
                iWindowManagerStub.getDeclaredMethod("asInterface", IBinder::class.java)
            val iWindowManager = asInterfaceMethod.invoke(null, windowBinder)
            val iWindowManagerClass = Class.forName("android.view.IWindowManager")
            val (screenCaptureClassName, captureArgsClassName) = try {
                Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs")
                Pair(
                    "android.window.ScreenCaptureInternal",
                    "android.window.ScreenCaptureInternal\$CaptureArgs"
                )
            } catch (e: ClassNotFoundException) {
                Pair("android.window.ScreenCapture", "android.window.ScreenCapture\$CaptureArgs")
            }
            val captureArgsBuilderClass = Class.forName("$captureArgsClassName\$Builder")
            val builder = captureArgsBuilderClass.newInstance()

            val setSourceCropMethod =
                captureArgsBuilderClass.methods.first { it.name == "setSourceCrop" }
            setSourceCropMethod.invoke(builder, Rect(0, 0, width, height))

            val buildMethod = captureArgsBuilderClass.methods.first { it.name == "build" }
            val captureArgs = buildMethod.invoke(builder)
            val screenCaptureClass = Class.forName(screenCaptureClassName)
            val syncListenerMethod =
                screenCaptureClass.methods.first { it.name == "createSyncCaptureListener" }
            val syncListener = syncListenerMethod.invoke(null)
            val captureDisplayMethod = iWindowManagerClass.methods.firstOrNull {
                it.name == "captureDisplay" && it.parameterTypes.size >= 3 && it.parameterTypes[1].name == captureArgsClassName
            } ?: throw NoSuchMethodException("未找到 captureDisplay 方法")
            val args = arrayOfNulls<Any>(captureDisplayMethod.parameterTypes.size)
            args[0] = displayId
            args[1] = captureArgs
            args[2] = syncListener
            for (i in 3 until args.size) {
                val type = captureDisplayMethod.parameterTypes[i]
                args[i] = when (type) {
                    Int::class.javaPrimitiveType -> 0
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }

            captureDisplayMethod.invoke(iWindowManager, *args)
            val getBufferMethod = syncListener.javaClass.methods.first { it.name == "getBuffer" }
            val screenshotBuffer = getBufferMethod.invoke(syncListener)

            if (screenshotBuffer != null) {
                val hwBufferMethod =
                    screenshotBuffer.javaClass.methods.first { it.name == "getHardwareBuffer" }
                val colorSpaceMethod =
                    screenshotBuffer.javaClass.methods.first { it.name == "getColorSpace" }

                val hardwareBuffer = hwBufferMethod.invoke(screenshotBuffer) as HardwareBuffer
                val colorSpace = colorSpaceMethod.invoke(screenshotBuffer) as ColorSpace

                val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                hardwareBuffer.close()
                return bitmap
            }
        } catch (_: Exception) {
        }
        return null
    }

    /**
     * Android 11-12，LayerStack 并行镜像克隆（无损原屏渲染）
     */
    @SuppressLint("DiscouragedPrivateApi")
    private fun captureByLayerStackMirror(displayId: Int, width: Int, height: Int): Bitmap? {
        var imageReader: ImageReader? = null
        var mirrorDisplayToken: IBinder? = null
        try {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val dmgInstance = dmgClass.getMethod("getInstance").invoke(null)
            val displayInfo = dmgClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
                .invoke(dmgInstance, displayId) ?: return null
            val layerStack =
                displayInfo.javaClass.getDeclaredField("layerStack").getInt(displayInfo)
            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val scClass = Class.forName("android.view.SurfaceControl")
            val createDisplayMethod = scClass.getDeclaredMethod(
                "createDisplay", String::class.java, Boolean::class.javaPrimitiveType
            )
            mirrorDisplayToken =
                createDisplayMethod.invoke(null, "TmpParallelMirror_$displayId", false) as IBinder
            val transactionClass = Class.forName("android.view.SurfaceControl\$Transaction")
            val transaction = transactionClass.newInstance()

            transactionClass.getMethod(
                "setDisplaySurface", IBinder::class.java, android.view.Surface::class.java
            ).invoke(transaction, mirrorDisplayToken, imageReader.surface)
            transactionClass.getMethod(
                "setDisplayLayerStack", IBinder::class.java, Int::class.javaPrimitiveType
            ).invoke(transaction, mirrorDisplayToken, layerStack)
            transactionClass.getMethod(
                "setDisplayProjection",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
                Rect::class.java,
                Rect::class.java
            ).invoke(
                transaction,
                mirrorDisplayToken,
                0,
                Rect(0, 0, width, height),
                Rect(0, 0, width, height)
            )
            transactionClass.getMethod("apply").invoke(transaction)
            Thread.sleep(40)
            val image = imageReader.acquireLatestImage() ?: return null
            return image.use {
                val hardwareBuffer = it.hardwareBuffer ?: return null
                hardwareBuffer.use { buf ->
                    Bitmap.wrapHardwareBuffer(buf, null)
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                if (mirrorDisplayToken != null) {
                    val scClass = Class.forName("android.view.SurfaceControl")
                    scClass.getMethod("destroyDisplay", IBinder::class.java)
                        .invoke(null, mirrorDisplayToken)
                }
                imageReader?.close()
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * Android 10
     */
    @SuppressLint("PrivateApi")
    private fun captureAndroid10AndBelow(displayId: Int, width: Int, height: Int): Bitmap? {
        val scClass = try {
            Class.forName("android.view.SurfaceControl")
        } catch (e: Exception) {
            return null
        }

        // 尝试使用针对指定 displayId 的 Token 截屏方式
        try {
            val token = getDisplayTokenForId(scClass, displayId)
            if (token != null) {
                val method = scClass.methods.firstOrNull {
                    it.name == "screenshot" && it.returnType == Bitmap::class.java && it.parameterTypes.firstOrNull() == IBinder::class.java
                }
                if (method != null) {
                    method.isAccessible = true
                    val paramTypes = method.parameterTypes
                    val args = arrayOfNulls<Any>(paramTypes.size)
                    args[0] = token
                    for (i in 1 until paramTypes.size) {
                        val type = paramTypes[i]
                        args[i] = when {
                            type == Rect::class.java -> Rect(0, 0, width, height)
                            type == Int::class.javaPrimitiveType -> if (i == 2) width else if (i == 3) height else 0
                            type == Boolean::class.javaPrimitiveType -> true
                            else -> null
                        }
                    }
                    val bitmap = method.invoke(null, *args) as? Bitmap
                    if (bitmap != null) {
                        return bitmap
                    }
                }
            }
        } catch (_: Exception) {
        }

        if (displayId == 0) {
            try {
                val method = scClass.getDeclaredMethod(
                    "screenshot",
                    Rect::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                method.isAccessible = true
                val bitmap =
                    method.invoke(null, Rect(0, 0, width, height), width, height, 0) as? Bitmap
                if (bitmap != null) {
                    return bitmap
                }
            } catch (_: Exception) {
            }
        }

        return null
    }

    private fun getDisplayTokenForId(scClass: Class<*>, displayId: Int): IBinder? {
        return try {
            if (displayId == 0) {
                runCatching {
                    val m = scClass.getDeclaredMethod("getInternalDisplayToken")
                    m.isAccessible = true
                    return m.invoke(null) as? IBinder
                }
            }
            runCatching {
                val m = scClass.getDeclaredMethod(
                    "getPhysicalDisplayToken", Long::class.javaPrimitiveType
                )
                m.isAccessible = true
                return m.invoke(null, displayId.toLong()) as? IBinder
            }
            runCatching {
                val m = scClass.getDeclaredMethod("getBuiltInDisplay", Int::class.javaPrimitiveType)
                m.isAccessible = true
                return m.invoke(null, displayId) as? IBinder
            }
            null
        } catch (_: Exception) {
            null
        }
    }


    private fun getCurrentUserId(): Int {
        if (userId != -1) return userId
        userId = try {
            val amClass = Class.forName("android.app.ActivityManager")
            amClass.getMethod("getCurrentUser").invoke(null) as Int
        } catch (_: Exception) {
            0
        }
        return userId
    }

    override fun getUidRxBytes(uid: Int): Long {
        return UidTrafficMonitor.getUidRxBytes(uid)
    }
}