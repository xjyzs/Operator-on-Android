package com.xjyzs.operator

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xjyzs.operator.ui.ModelSelectorDialog
import com.xjyzs.operator.ui.ReasoningTierSelectorDialog
import com.xjyzs.operator.ui.theme.OperatorTheme
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.AppInfo
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.RunningState
import com.xjyzs.operator.utils.clickVibrate
import com.xjyzs.operator.utils.data.BranchInfo
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.ChatRepository
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.ModelConfigRepository
import com.xjyzs.operator.utils.data.ModelsStoreData
import com.xjyzs.operator.utils.data.REASONING_DEFAULT_KEY
import com.xjyzs.operator.utils.data.Role
import com.xjyzs.operator.utils.data.SessionTokens
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.data.SharedState.apiPref
import com.xjyzs.operator.utils.execute.CPUFreq
import com.xjyzs.operator.utils.execute.ShellExecutor
import com.xjyzs.operator.utils.execute.ShellType
import com.xjyzs.operator.utils.getCachedInstalledApps
import com.xjyzs.operator.utils.getInstalledApps
import com.xjyzs.operator.utils.preloadAppsInBackground
import com.xjyzs.operator.utils.restoreImeOnLaunch
import com.xjyzs.operator.utils.ui.AppSelectorDialog
import com.xjyzs.operator.utils.ui.ChatAutoScrollEffect
import com.xjyzs.operator.utils.ui.ChatAutoScrollState
import com.xjyzs.operator.utils.ui.LeftDrawer
import com.xjyzs.operator.utils.ui.MainScreenMessageItem
import com.xjyzs.operator.utils.ui.VirtualDisplayViewer
import com.xjyzs.operator.utils.ui.mainButtonAction
import com.xjyzs.operator.utils.ui.parseContent
import com.xjyzs.operator.utils.ui.rememberChatAutoScrollState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SharedState.init(this)
        setContent {
            OperatorTheme {
                Surface(
                    modifier = Modifier.fillMaxSize()
                ) { MainUI() }
            }
        }
    }
}

data class SessionItem(
    val id: Long, val title: String
)

@SuppressLint("BatteryLife")
@Composable
fun MainUI() {
    ReportDrawn()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val vibrator = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    val executor = remember { ShellExecutor.getInstance() }
    val sessionTitlesPref =
        remember { context.getSharedPreferences("session_titles", Context.MODE_PRIVATE) }

    var accessibilityDialog by remember { mutableStateOf(false) }
    var imeDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var showDialog by remember { mutableStateOf(false) }
    var showVirtualScreenPreview by remember { mutableStateOf(false) }

    var installedApps by remember { mutableStateOf(getCachedInstalledApps(context).orEmpty()) }
    var isLoadingApps by remember { mutableStateOf(false) }

    val leftDrawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val rightDrawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val usePermanentDrawer = LocalConfiguration.current.screenWidthDp >= 500
    val shouldComposeRightDrawer by remember {
        derivedStateOf {
            rightDrawerState.currentValue != DrawerValue.Closed || rightDrawerState.targetValue != DrawerValue.Closed || rightDrawerState.isAnimationRunning
        }
    }
    val shouldComposeLeftDrawer by remember(usePermanentDrawer) {
        derivedStateOf {
            usePermanentDrawer || leftDrawerState.currentValue != DrawerValue.Closed || leftDrawerState.targetValue != DrawerValue.Closed || leftDrawerState.isAnimationRunning
        }
    }

    val messages by ChatRepository.messages.collectAsStateWithLifecycle()
    val toolResults by ChatRepository.toolResults.collectAsStateWithLifecycle()
    val branchInfoMap by ChatRepository.branchInfo.collectAsStateWithLifecycle()
    val runningState by AgentController.runningState.collectAsStateWithLifecycle()
    val currentSessionId by ChatRepository.currentSessionIdState.collectAsStateWithLifecycle()
    val sessionTokens by ChatRepository.sessionTokens.collectAsStateWithLifecycle()
    val modelsData by ModelConfigRepository.data.collectAsStateWithLifecycle()

    var inputMsg by remember { mutableStateOf(TextFieldValue("")) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    val inputFocusRequester = remember { FocusRequester() }
    val lazyListState = rememberLazyListState()
    val autoScrollState = rememberChatAutoScrollState()

    var sessionsList by remember { mutableStateOf<List<SessionItem>>(emptyList()) }
    var titleRefreshTick by remember { mutableIntStateOf(0) }
    var openRenameDialog by remember { mutableStateOf(false) }
    var openDelDialog by remember { mutableStateOf(false) }
    var editingSessionId by remember { mutableLongStateOf(1L) }
    var renameText by remember { mutableStateOf(TextFieldValue("")) }

    BackHandler(enabled = rightDrawerState.isOpen) {
        scope.launch { rightDrawerState.close() }
    }
    BackHandler(enabled = !rightDrawerState.isOpen && leftDrawerState.isOpen) {
        scope.launch { leftDrawerState.close() }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            ChatRepository.init(appContext)
        }
        Looper.myQueue().addIdleHandler {
            preloadAppsInBackground(appContext, includeAiApps = true)
            false
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            restoreImeOnLaunch()
        }
    }

    LaunchedEffect(showDialog) {
        if (showDialog) {
            val cached = getCachedInstalledApps(context)
            if (cached != null) {
                installedApps = cached
            } else {
                isLoadingApps = installedApps.isEmpty()
                installedApps = getInstalledApps(context)
                isLoadingApps = false
            }
        }
    }

    LaunchedEffect(Unit) {
        val useShizuku = apiPref.getBoolean("useShizuku", false)
        val targetType = if (useShizuku) ShellType.SHIZUKU else ShellType.ROOT
        executor.close()
        executor.setShellType(targetType)
        var hasShell = false

        try {
            if (targetType == ShellType.SHIZUKU) {
                var retries = 0
                while (!Shizuku.pingBinder() && retries < 10) {
                    delay(200.milliseconds)
                    retries++
                }
            }
            val result = executor.execute("id")
            if (result.isSuccess && (result.stdout.contains("uid=0") || result.stdout.contains("uid=2000") || result.stdout.contains(
                    "shell"
                ) || result.stdout.contains("root"))
            ) hasShell = true

            if (hasShell) scope.launch {
                CPUFreq.init()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (!hasShell) {
            context.startActivity(Intent(context, WelcomeActivity::class.java))
            (context as ComponentActivity).finish()
            return@LaunchedEffect
        }

        try {
            val list = executor.execute("ime list -a -s").stdout.split("\n").map { it.trim() }
                .filter { it.isNotBlank() }
            SharedState.imeLst.clear()
            SharedState.imeLst.addAll(list)
            executor.execute("ime enable com.android.adbkeyboard/.AdbIME")
            executor.execute("pm grant com.xjyzs.operator android.permission.GRANT_RUNTIME_PERMISSIONS")
            executor.execute("pm grant com.xjyzs.operator android.permission.CAPTURE_VIDEO_OUTPUT")
            executor.execute("pm grant com.xjyzs.operator android.permission.CAPTURE_SECURE_VIDEO_OUTPUT")
            executor.execute("pm grant com.xjyzs.operator android.permission.ADD_TRUSTED_DISPLAY")
            executor.execute("pm grant com.xjyzs.operator android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY")
        } catch (_: Exception) {
        }
        try {
            val targetService = "com.xjyzs.operator/.FloatingWindowService"
            val currentServices = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            val servicesList = currentServices.split(":").filter { it.isNotEmpty() }.toMutableList()
            if (!servicesList.contains(targetService)) {
                servicesList.add(targetService)
                val newServices = servicesList.joinToString(":")
                try {
                    executor.execute("settings put secure enabled_accessibility_services \"$newServices\"")
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        withContext(Dispatchers.IO) {
            InputControlUtils.init(context)
        }
        while (true) {
            delay(1000.milliseconds)
            if (FloatingWindowService.isRunning) {
                accessibilityDialog = false
                break
            }
            accessibilityDialog = true
        }
    }

    val refreshSessions: suspend () -> Unit = {
        val (ids, firstMsgsMap) = withContext(Dispatchers.IO) {
            ChatRepository.getAllSessionIds() to ChatRepository.getAllSessionFirstUserMessages()
        }
        val defaultNew = context.getString(R.string.new_conversation)
        val items = withContext(Dispatchers.IO) {
            ids.map { id ->
                val custom = sessionTitlesPref.getString("title_$id", null)
                val firstMsg = firstMsgsMap[id]
                val title = if (!custom.isNullOrBlank()) {
                    custom
                } else if (!firstMsg.isNullOrBlank()) {
                    val parsed = parseContent(firstMsg).userTask
                    if (parsed.isNotBlank()) parsed
                    else {
                        val clean = firstMsg.replace("\n", " ").trim()
                        if (clean.length > 20) clean.take(20) + "..." else clean
                    }
                } else {
                    "$defaultNew $id"
                }
                SessionItem(id, title)
            }
        }
        sessionsList = items
    }

    LaunchedEffect(shouldComposeLeftDrawer, currentSessionId, messages.size) {
        if (shouldComposeLeftDrawer) {
            refreshSessions()
        }
    }

    LaunchedEffect(currentSessionId) {
        autoScrollState.shouldAutoScroll = true
    }

    val firstUserMsgText = messages.firstOrNull { it.role == Role.USER }?.text
    val currentSessionTitle by remember(
        currentSessionId, sessionsList, firstUserMsgText, titleRefreshTick
    ) {
        derivedStateOf {
            val custom = sessionTitlesPref.getString("title_$currentSessionId", null)
            if (!custom.isNullOrBlank()) {
                custom
            } else {
                sessionsList.find { it.id == currentSessionId }?.title
                    ?: firstUserMsgText?.takeIf { it.isNotBlank() }?.let { raw ->
                        val parsed = parseContent(raw).userTask
                        parsed.ifBlank {
                            val clean = raw.replace("\n", " ").trim()
                            if (clean.length > 20) clean.take(20) + "..." else clean
                        }
                    } ?: ""
            }
        }
    }

    val handleMainButton: (String) -> Unit = { textToSend ->
        val editTarget = editingMessage
        if (editTarget != null && textToSend.isBlank() && (runningState == RunningState.STOP || runningState == RunningState.TAKE_OVER)) {
            // Do not allow sending empty text when editing a message
        } else {
            scope.launch {
                mainButtonAction(
                    textToSend, executor, context, {
                    inputMsg = TextFieldValue("")
                    editingMessage = null
                }, {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                }, branchParentId = editTarget?.parentId
                )
            }
        }
    }

    if (accessibilityDialog) {
        AlertDialog(onDismissRequest = {}, confirmButton = {
            TextButton({
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }) { Text(stringResource(R.string.confirm)) }
        }, title = {
            Text(
                stringResource(
                    R.string.accessibility_permission_request, stringResource(R.string.app_name)
                )
            )
        }, text = { Text(stringResource(R.string.accessibility_permission_text)) })
    }

    if (imeDialog) {
        AlertDialog(
            onDismissRequest = { imeDialog = false },
            confirmButton = {
                TextButton({
                    try {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            "https://github.com/senzhk/ADBKeyBoard/releases/tag/v2.5-dev".toUri()
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        context.startActivity(intent)
                        context.sendBroadcast(Intent("ACTION_KILL_SELF"))
                    } catch (_: Exception) {
                    }
                }) { Text(stringResource(R.string.confirm)) }
            },
            title = { Text(stringResource(R.string.adb_keyboard_required_title)) },
            text = { Text(stringResource(R.string.adb_keyboard_required_desc)) })
    }

    if (showUrlDialog) {
        AlertDialog(onDismissRequest = { showUrlDialog = false }, confirmButton = {
            TextButton({ showUrlDialog = false }) { Text(stringResource(R.string.confirm)) }
        }, title = { Text(stringResource(R.string.access_url_title)) }, text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                WebRemoteServer.getAllUrls().forEach { url ->
                    SelectionContainer {
                        Text(
                            url, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
            }
        })
    }

    if (openRenameDialog) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        AlertDialog(
            onDismissRequest = { openRenameDialog = false },
            title = { Text(stringResource(R.string.rename_conversation)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    textStyle = TextStyle(fontSize = 18.sp),
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    openRenameDialog = false
                    val newName = renameText.text.trim()
                    if (newName.isNotEmpty()) {
                        sessionTitlesPref.edit {
                            putString("title_$editingSessionId", newName)
                        }
                        titleRefreshTick++
                        scope.launch { refreshSessions() }
                    }
                }) {
                    Text(stringResource(R.string.done))
                }
            },
            dismissButton = {
                TextButton(onClick = { openRenameDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            })
    }

    if (openDelDialog) {
        AlertDialog(
            onDismissRequest = { openDelDialog = false },
            title = { Text(stringResource(R.string.delete_conversation)) },
            text = { Text(stringResource(R.string.delete_conversation_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    openDelDialog = false
                    scope.launch {
                        sessionTitlesPref.edit { remove("title_$editingSessionId") }
                        titleRefreshTick++
                        if (editingSessionId == currentSessionId) {
                            editingMessage = null
                        }
                        ChatRepository.deleteSession(editingSessionId)
                        refreshSessions()
                    }
                }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { openDelDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            })
    }

    if (showDialog) {
        AppSelectorDialog(
            apps = installedApps,
            onDismiss = { showDialog = false },
            onAppSelected = { app ->
                showDialog = false
                if (InputControlUtils.displayId == -1) {
                    InputControlUtils.createVirtualDisplay(
                        DisplayMetricsStore.width,
                        DisplayMetricsStore.height,
                        DisplayMetricsStore.densityDpi
                    )
                }
                InputControlUtils.moveAppToDisplay(
                    app.packageName, InputControlUtils.displayId
                )
            },
            isLoading = isLoadingApps
        )
    }

    if (showVirtualScreenPreview) {
        FullscreenVirtualScreen(onClose = {
            showVirtualScreenPreview = false
        })
    } else {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            ModalNavigationDrawer(
                drawerState = rightDrawerState,
                gesturesEnabled = !leftDrawerState.isOpen,
                drawerContent = {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        ModalDrawerSheet(
                            modifier = Modifier.width(260.dp)
                        ) {
                            if (shouldComposeRightDrawer) {
                                RightDrawerContent(
                                    usesVirtualScreen = SharedState.usesVirtualDisplay.collectAsStateWithLifecycle().value,
                                    sessionTokens = sessionTokens,
                                    onViewVirtualScreen = {
                                        scope.launch { rightDrawerState.close() }
                                        showVirtualScreenPreview = true
                                    },
                                    onLaunchApp = {
                                        scope.launch { rightDrawerState.close() }
                                        clickVibrate(vibrator)
                                        showDialog = true
                                    },
                                    onSelectIme = { ime ->
                                        scope.launch { executor.execute("ime set $ime") }
                                    },
                                    onShowUrlDialog = { showUrlDialog = true },
                                    onToggleServer = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                if (RemoteBridge.serverRunning.value) WebRemoteServer.stop()
                                                else WebRemoteServer.start()
                                            }
                                        }
                                    },
                                    onOpenSettings = {
                                        val intent = Intent(context, ConfigActivity::class.java)
                                        context.startActivity(intent)
                                    })
                            }
                        }
                    }
                }) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    LeftDrawer(
                        usePermanentDrawer,
                        drawerState = leftDrawerState,
                        gesturesEnabled = !rightDrawerState.isOpen,
                        drawerContent = {
                            ModalDrawerSheet(
                                Modifier.width(300.dp),
                                drawerContainerColor = MaterialTheme.colorScheme.surface
                            ) {
                                if (shouldComposeLeftDrawer) {
                                    LeftDrawerContent(
                                        sessions = sessionsList,
                                        currentSessionId = currentSessionId,
                                        onSelectSession = { sid ->
                                            scope.launch {
                                                leftDrawerState.close()
                                                if (sid != currentSessionId) {
                                                    if (AgentController.runningState.value != RunningState.STOP) {
                                                        Toast.makeText(
                                                            context,
                                                            context.getString(R.string.ai_answering),
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    } else {
                                                        editingMessage = null
                                                        autoScrollState.shouldAutoScroll = true
                                                        ChatRepository.switchSession(sid)
                                                    }
                                                }
                                            }
                                        },
                                        onNewSession = {
                                            if (AgentController.runningState.value != RunningState.STOP) {
                                                Toast.makeText(
                                                    context,
                                                    context.getString(R.string.ai_answering),
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                scope.launch {
                                                    leftDrawerState.close()
                                                    editingMessage = null
                                                    ChatRepository.newSession()
                                                    refreshSessions()
                                                }
                                            }
                                        },
                                        onRenameSession = { sid, currentTitle ->
                                            editingSessionId = sid
                                            renameText = TextFieldValue(
                                                currentTitle,
                                                selection = TextRange(0, currentTitle.length)
                                            )
                                            openRenameDialog = true
                                        },
                                        onDeleteSession = { sid ->
                                            editingSessionId = sid
                                            openDelDialog = true
                                        },
                                        vibrator = vibrator
                                    )
                                }
                            }
                        }) {
                        MainScaffold(
                            currentSessionTitle = currentSessionTitle,
                            onOpenLeftDrawer = { scope.launch { leftDrawerState.open() } },
                            onOpenRightDrawer = { scope.launch { rightDrawerState.open() } },
                            usePermanentDrawer = usePermanentDrawer,
                            messages = messages,
                            toolResults = toolResults,
                            branchInfoMap = branchInfoMap,
                            runningState = runningState,
                            inputMsg = inputMsg,
                            onInputMsgChange = { inputMsg = it },
                            isEditing = editingMessage != null,
                            onCancelEdit = {
                                editingMessage = null
                                inputMsg = TextFieldValue("")
                            },
                            onEditMessage = { msg, taskText ->
                                if (AgentController.runningState.value == RunningState.RUNNING || AgentController.runningState.value == RunningState.CONNECTING) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.ai_answering),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    editingMessage = msg
                                    inputMsg = TextFieldValue(
                                        taskText, selection = TextRange(taskText.length)
                                    )
                                    inputFocusRequester.requestFocus()
                                    keyboardController?.show()
                                }
                            },
                            onSwitchBranch = { msgId, delta ->
                                if (AgentController.runningState.value == RunningState.RUNNING || AgentController.runningState.value == RunningState.CONNECTING) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.ai_answering),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    if (AgentController.runningState.value == RunningState.TAKE_OVER) {
                                        AgentController.stop()
                                    }
                                    editingMessage = null
                                    scope.launch {
                                        ChatRepository.switchBranch(msgId, delta)
                                    }
                                }
                            },
                            onSend = handleMainButton,
                            modelsData = modelsData,
                            onSelectModel = { providerId, modelId ->
                                scope.launch {
                                    ModelConfigRepository.setActiveModel(providerId, modelId)
                                }
                            },
                            onSelectReasoningTier = { providerId, modelId, tier ->
                                scope.launch {
                                    ModelConfigRepository.setModelReasoningTier(
                                        providerId, modelId, tier
                                    )
                                }
                            },
                            inputFocusRequester = inputFocusRequester,
                            lazyListState = lazyListState,
                            autoScrollState = autoScrollState,
                            vibrator = vibrator,
                            keyboardController = keyboardController,
                            focusManager = focusManager
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LeftDrawerContent(
    sessions: List<SessionItem>,
    currentSessionId: Long,
    onSelectSession: (Long) -> Unit,
    onNewSession: () -> Unit,
    onRenameSession: (Long, String) -> Unit,
    onDeleteSession: (Long) -> Unit,
    vibrator: Vibrator
) {
    var showMenuForId by remember { mutableLongStateOf(-1L) }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.conversation_history),
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {
                        clickVibrate(vibrator)
                        onNewSession()
                    }, contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.new_conversation),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(sessions, key = { it.id }) { session ->
                val isCurrent = session.id == currentSessionId
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .combinedClickable(onClick = {
                            clickVibrate(vibrator)
                            onSelectSession(session.id)
                        }, onLongClick = {
                            clickVibrate(vibrator)
                            showMenuForId = session.id
                        })
                        .background(if (isCurrent) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                ) {
                    Text(
                        text = session.title,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        fontSize = 17.sp,
                        fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    DropdownMenu(
                        expanded = showMenuForId == session.id,
                        onDismissRequest = { showMenuForId = -1L }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.rename)) },
                            onClick = {
                                val sid = session.id
                                val title = session.title
                                showMenuForId = -1L
                                onRenameSession(sid, title)
                            })
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            onClick = {
                                val sid = session.id
                                showMenuForId = -1L
                                onDeleteSession(sid)
                            })
                    }
                }
            }
        }
    }
}

@Composable
fun RightDrawerContent(
    usesVirtualScreen: Boolean,
    sessionTokens: SessionTokens,
    onViewVirtualScreen: () -> Unit,
    onLaunchApp: () -> Unit,
    onSelectIme: (String) -> Unit,
    onShowUrlDialog: () -> Unit,
    onToggleServer: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            // 控制
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(10.dp)
            ) {
                Text(
                    stringResource(R.string.control_section),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
                )
                if (usesVirtualScreen) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onViewVirtualScreen) {
                            Text(stringResource(R.string.view_virtual_screen), fontSize = 15.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onLaunchApp) {
                            Text(stringResource(R.string.launch_app), fontSize = 15.sp)
                        }
                    }
                } else {
                    Text(
                        stringResource(R.string.input_method_section),
                        fontSize = 18.sp,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 4.dp)
                    )
                    Column {
                        SharedState.imeLst.forEach { ime ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectIme(ime) }
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .padding(10.dp, 8.dp)) {
                                Text(ime.substringAfterLast("."), fontSize = 15.sp)
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Tokens
            val cacheHitText = if (sessionTokens.promptTokens > 0L) {
                String.format(Locale.US, "%.1f%%", sessionTokens.cacheHitPercent)
            } else {
                "0%"
            }
            val speedText =
                if (sessionTokens.generationDurationNs > 0L && sessionTokens.completionTokens > 0L) {
                    String.format(Locale.US, "%.1f tok/s", sessionTokens.outputSpeedTokPerSec)
                } else {
                    "0 tok/s"
                }
            val ttftText = if (sessionTokens.ttftCount > 0L) {
                val ms = sessionTokens.avgTtftMs
                if (ms < 1000.0) String.format(Locale.US, "%.0f ms", ms)
                else String.format(Locale.US, "%.2f s", ms / 1000.0)
            } else {
                "0 ms"
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.tokens_label),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.input_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            sessionTokens.promptTokens.toString(),
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    Column(Modifier.weight(0.9f)) {
                        Text(
                            stringResource(R.string.output_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            sessionTokens.completionTokens.toString(),
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.cache_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            sessionTokens.cachedTokens.toString(),
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    Column(Modifier.weight(0.9f)) {
                        Text(
                            stringResource(R.string.cache_hit_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            cacheHitText,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.output_speed_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            speedText,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    Column(Modifier.weight(0.9f)) {
                        Text(
                            stringResource(R.string.avg_ttft_label),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        Text(
                            ttftText,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 远程管理
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.remote_management),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .weight(1f)
                    )
                    val port by RemoteBridge.port
                    Badge(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onShowUrlDialog() },
                        MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(":$port", fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    val serverRunning by RemoteBridge.serverRunning
                    TextButton(onClick = onToggleServer) {
                        Text(
                            stringResource(if (serverRunning) R.string.stop else R.string.start),
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start
        ) {
            IconButton(
                onClick = onOpenSettings, colors = IconButtonDefaults.iconButtonColors(
                    containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = 0.1f
                    )
                )
            ) {
                Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
            }
        }
    }
}

@Composable
fun MainScaffold(
    currentSessionTitle: String,
    onOpenLeftDrawer: () -> Unit,
    onOpenRightDrawer: () -> Unit,
    usePermanentDrawer: Boolean,
    messages: List<ChatMessage>,
    toolResults: Map<String, String>,
    branchInfoMap: Map<Long, BranchInfo>,
    runningState: RunningState,
    inputMsg: TextFieldValue,
    onInputMsgChange: (TextFieldValue) -> Unit,
    isEditing: Boolean,
    onCancelEdit: () -> Unit,
    onEditMessage: (ChatMessage, String) -> Unit,
    onSwitchBranch: (Long, Int) -> Unit,
    onSend: (String) -> Unit,
    modelsData: ModelsStoreData,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onSelectReasoningTier: (providerId: String, modelId: String, tier: String?) -> Unit,
    inputFocusRequester: FocusRequester,
    lazyListState: LazyListState,
    autoScrollState: ChatAutoScrollState,
    vibrator: Vibrator,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    focusManager: androidx.compose.ui.focus.FocusManager
) {
    Scaffold(topBar = {
        TopAppBar(title = {
            Text(
                text = currentSessionTitle.ifEmpty { stringResource(R.string.app_name) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }, navigationIcon = {
            if (!usePermanentDrawer) {
                IconButton(
                    onClick = {
                        clickVibrate(vibrator)
                        onOpenLeftDrawer()
                    }, colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = 0.1f
                        )
                    )
                ) {
                    Icon(
                        Icons.Default.Menu,
                        contentDescription = stringResource(R.string.conversation_history)
                    )
                }
            }
        }, actions = {
            IconButton(
                onClick = {
                    clickVibrate(vibrator)
                    onOpenRightDrawer()
                }, colors = IconButtonDefaults.iconButtonColors(
                    containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = 0.1f
                    )
                )
            ) {
                Icon(
                    Icons.Default.Settings, contentDescription = stringResource(R.string.settings)
                )
            }
        })
    }, bottomBar = {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp, 0.dp, 8.dp, 8.dp)
                .imePadding()
                .shadow(elevation = 1.dp, shape = RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(
                    visible = isEditing,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Row(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(
                                start = 16.dp, end = 10.dp, top = 8.dp, bottom = 4.dp
                            ), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.edit_input),
                            style = MaterialTheme.typography.labelMedium
                        )
                        Spacer(Modifier.weight(1f))
                        Icon(
                            Icons.Default.Close,
                            stringResource(R.string.cancel),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable {
                                    clickVibrate(vibrator)
                                    onCancelEdit()
                                }
                                .padding(4.dp))
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 8.dp, top = 8.dp)
                ) {
                    BasicTextField(
                        value = inputMsg,
                        onValueChange = onInputMsgChange,
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .fillMaxWidth()
                            .focusRequester(inputFocusRequester),
                        textStyle = LocalTextStyle.current.copy(
                            color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 5,
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier.padding(vertical = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (inputMsg.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.input_command_hint),
                                        style = LocalTextStyle.current.copy(
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 15.sp
                                        )
                                    )
                                }
                                innerTextField()
                            }
                        })
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeProvider = modelsData.activeProvider
                        val activeModel = modelsData.activeModel
                        val modelDisplayName = activeModel?.name?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.not_configured)
                        val tierDisplay = if (activeModel?.reasoningEnabled == true) {
                            activeModel.selectedTier?.takeIf {
                                it.isNotBlank() && it != REASONING_DEFAULT_KEY
                            } ?: stringResource(R.string.reasoning_tier_default)
                        } else null

                        var checked by remember { mutableStateOf(false) }
                        var showModelPickerDialog by remember { mutableStateOf(false) }
                        var showReasoningPickerDialog by remember { mutableStateOf(false) }

                        if (showModelPickerDialog) {
                            ModelSelectorDialog(
                                modelsData = modelsData,
                                vibrator = vibrator,
                                onDismiss = { showModelPickerDialog = false },
                                onSelectModel = { providerId, modelId ->
                                    showModelPickerDialog = false
                                    onSelectModel(providerId, modelId)
                                })
                        }

                        if (showReasoningPickerDialog && activeProvider != null && activeModel != null && activeModel.reasoningEnabled) {
                            ReasoningTierSelectorDialog(
                                model = activeModel,
                                vibrator = vibrator,
                                onDismiss = { showReasoningPickerDialog = false },
                                onSelectTier = { tier ->
                                    showReasoningPickerDialog = false
                                    onSelectReasoningTier(activeProvider.id, activeModel.id, tier)
                                })
                        }

                        Box {
                            SplitButtonLayout(leadingButton = {
                                SplitButtonDefaults.LeadingButton(
                                    onClick = {
                                        clickVibrate(vibrator)
                                        checked = !checked
                                    },
                                    modifier = Modifier
                                        .height(36.dp)
                                        .widthIn(72.dp, 144.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondary.copy(
                                            alpha = 0.8f
                                        )
                                    ),
                                    contentPadding = PaddingValues(start = 10.dp, end = 6.dp)
                                ) {
                                    Text(
                                        text = modelDisplayName.substringAfterLast('/'),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (tierDisplay != null) {
                                        Spacer(Modifier.size(4.dp))
                                        Text(
                                            text = tierDisplay,
                                            maxLines = 1,
                                            color = Color(0xffd7d7d7)
                                        )
                                    }
                                }
                            }, trailingButton = {
                                SplitButtonDefaults.TrailingButton(
                                    checked = checked,
                                    onCheckedChange = {
                                        checked = it
                                        clickVibrate(vibrator)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondary.copy(
                                            alpha = 0.8f
                                        )
                                    ),
                                    modifier = Modifier
                                        .height(36.dp)
                                        .width(36.dp),
                                    contentPadding = PaddingValues()
                                ) {
                                    val rotation: Float by animateFloatAsState(
                                        targetValue = if (checked) 180f else 0f
                                    )
                                    Icon(
                                        Icons.Filled.KeyboardArrowDown,
                                        modifier = Modifier
                                            .size(SplitButtonDefaults.TrailingIconSize)
                                            .graphicsLayer {
                                                this.rotationZ = rotation
                                            },
                                        contentDescription = null
                                    )
                                }
                            })

                            DropdownMenu(
                                expanded = checked,
                                onDismissRequest = { checked = false },
                                modifier = Modifier.widthIn(min = 240.dp, max = 320.dp)
                            ) {
                                DropdownMenuItem(text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(R.string.model_label),
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                        Spacer(Modifier.width(24.dp))
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            text = modelDisplayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 160.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }, onClick = {
                                    clickVibrate(vibrator)
                                    checked = false
                                    showModelPickerDialog = true
                                })
                                if (activeModel?.reasoningEnabled == true && tierDisplay != null) {
                                    DropdownMenuItem(text = {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = stringResource(R.string.reasoning_level),
                                                style = MaterialTheme.typography.bodyLarge
                                            )
                                            Spacer(Modifier.width(24.dp))
                                            Spacer(Modifier.weight(1f))
                                            Text(
                                                text = tierDisplay,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }, onClick = {
                                        clickVibrate(vibrator)
                                        checked = false
                                        showReasoningPickerDialog = true
                                    })
                                }
                            }
                        }
                        Spacer(Modifier.size(8.dp))
                        val actionDesc = when (runningState) {
                            RunningState.STOP -> stringResource(R.string.send)
                            RunningState.RUNNING -> stringResource(R.string.stop)
                            else -> stringResource(R.string.stop)
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .clickable {
                                    clickVibrate(vibrator)
                                    onSend(inputMsg.text)
                                }, contentAlignment = Alignment.Center
                        ) {
                            val icon = when (runningState) {
                                RunningState.STOP -> Icons.Default.ArrowUpward
                                RunningState.RUNNING -> ImageVector.vectorResource(R.drawable.ic_rectangle)
                                else -> Icons.AutoMirrored.Filled.ArrowForward
                            }
                            if (runningState != RunningState.CONNECTING) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = actionDesc,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(24.dp)
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }) { innerPadding ->
        val visibleMessages = remember(messages) { messages.filter { it.role != Role.TOOL } }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null
                ) {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                }, state = lazyListState
        ) {
            items(items = visibleMessages, key = { it.id }) { msg ->
                MainScreenMessageItem(
                    msg = msg,
                    toolResults = toolResults,
                    branchInfo = branchInfoMap[msg.id],
                    onSwitchBranch = onSwitchBranch,
                    onEditMessage = onEditMessage,
                    vibrator = vibrator
                )
            }
            if (visibleMessages.isNotEmpty()) {
                item(key = "__bottom_anchor__") {
                    Spacer(Modifier.height(0.dp))
                }
            }
        }
        ChatAutoScrollEffect(
            lazyListState = lazyListState,
            autoScrollState = autoScrollState,
            visibleMessages = visibleMessages,
            toolResults = toolResults,
            branchInfoMap = branchInfoMap
        )
    }
}

@Composable
fun FullscreenVirtualScreen(
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val metrics = remember {
        val dm = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display.getRealMetrics(dm)
        else wm.defaultDisplay.getRealMetrics(dm)
        dm
    }
    val physicalWidth = metrics.widthPixels
    val physicalHeight = metrics.heightPixels
    val physicalDpi = metrics.densityDpi

    DisposableEffect(Unit) {
        val window = (context as ComponentActivity).window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        onDispose {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    BackHandler {
        onClose()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        VirtualDisplayViewer(
            modifier = Modifier.fillMaxSize(),
            width = physicalWidth,
            height = physicalHeight,
            densityDpi = physicalDpi,
        )
    }
}
