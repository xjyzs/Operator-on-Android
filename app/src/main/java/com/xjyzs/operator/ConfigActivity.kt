package com.xjyzs.operator

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xjyzs.operator.ui.theme.OperatorTheme
import com.xjyzs.operator.utils.clickVibrate
import com.xjyzs.operator.utils.data.ModelConfigRepository
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.getCachedInstalledApps
import com.xjyzs.operator.utils.getInstalledApps
import com.xjyzs.operator.utils.preloadAppsInBackground
import com.xjyzs.operator.utils.ui.AppSelectorDialog
import com.xjyzs.operator.utils.ui.CardEntry
import com.xjyzs.operator.ui.ProviderEditScreen
import com.xjyzs.operator.ui.ProviderListScreen
import com.xjyzs.operator.utils.ui.SmallTitle
import com.xjyzs.operator.utils.ui.SwitchRow
import com.xjyzs.operator.utils.ui.setVirtualDisplayEnabled
import android.os.Parcelable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SceneInfo
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.NavigationEventState
import androidx.navigationevent.compose.rememberNavigationEventState
import com.xjyzs.filetransfer.ui.animation.predictiveback.ScalePredictiveBackAnimation
import com.xjyzs.filetransfer.ui.navigation.rememberNavigator
import com.xjyzs.filetransfer.ui.viewmodel.PredictiveBackExitDirection
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize

private sealed interface ConfigScreen : NavKey, Parcelable {
    @Parcelize
    data object Main : ConfigScreen

    @Parcelize
    data object ProviderList : ConfigScreen

    @Parcelize
    data class ProviderEdit(val providerId: String? = null) : ConfigScreen
}

class ConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SharedState.init(this)
        enableEdgeToEdge()
        setContent {
            OperatorTheme {
                ConfigUI()
            }
        }
    }
}

@Composable
fun ConfigUI() {
    ReportDrawn()
    val context = LocalContext.current

    val vibrator = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    val navigator = rememberNavigator(ConfigScreen.Main)
    val predictiveBackHandler = remember {
        ScalePredictiveBackAnimation(PredictiveBackExitDirection.FOLLOW_GESTURE)
    }

    var gestureState: NavigationEventState<SceneInfo<NavKey>>? = null
    val scope = rememberCoroutineScope()

    val onBack: (() -> Unit) -> Unit = { callback ->
        scope.launch {
            predictiveBackHandler.onBackPressed(
                transitionState = gestureState?.transitionState,
                currentPageKey = navigator.current()
            )
            callback()
            navigator.pop()
        }
    }

    val entries =
        rememberDecoratedNavEntries(
            backStack = navigator.backStack, entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
                NavEntryDecorator(
                    onPop = { key -> predictiveBackHandler.onPagePop(key, scope) }) { content ->
                    with(predictiveBackHandler) {
                        Box(
                            Modifier.fillMaxSize().predictiveBackAnimationDecorator(
                                    gestureState?.transitionState,
                                    content.contentKey,
                                    navigator.current()
                                )
                        ) {
                            content.Content()
                        }
                    }
                }), entryProvider = entryProvider {
                entry<ConfigScreen.Main> {
                    ConfigMainScreen(
                        vibrator = vibrator,
                        onOpenProviderList = { navigator.push(ConfigScreen.ProviderList) })
                }
                entry<ConfigScreen.ProviderList> {
                    ProviderListScreen(
                        vibrator = vibrator,
                        onBack = { onBack {} },
                        onAddProvider = { navigator.push(ConfigScreen.ProviderEdit(null)) },
                        onEditProvider = { id -> navigator.push(ConfigScreen.ProviderEdit(id)) })
                }
                entry<ConfigScreen.ProviderEdit> { screen ->
                    ProviderEditScreen(
                        providerId = screen.providerId, vibrator = vibrator, onBack = { onBack {} })
                }
            })

    val sceneState = rememberSceneState(
        entries = entries,
        sceneStrategies = listOf(SinglePaneSceneStrategy()),
        sceneDecoratorStrategies = emptyList(),
        sharedTransitionScope = null,
        onBack = { onBack {} })

    gestureState = rememberNavigationEventState(
        currentInfo = SceneInfo(sceneState.currentScene),
        backInfo = sceneState.previousScenes.map { SceneInfo(it) })

    NavigationBackHandler(
        state = gestureState,
        isBackEnabled = navigator.backStack.size > 1,
        onBackCompleted = { cb -> onBack(cb) },
        onBackCancelled = { cb -> cb() })

    NavDisplay(
        sceneState = sceneState,
        navigationEventState = gestureState,
        sizeTransform = null,
        predictivePopTransitionSpec = { swipeEdge ->
            with(predictiveBackHandler) { onPredictivePopTransitionSpec(swipeEdge) }
        },
        popTransitionSpec = {
            with(predictiveBackHandler) { onPopTransitionSpec() }
        },
        transitionSpec = {
            with(predictiveBackHandler) { onTransitionSpec() }
        })
}

@Composable
private fun ConfigMainScreen(
    vibrator: Vibrator, onOpenProviderList: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scrollState = rememberScrollState()
    var showAppSelector by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf(getCachedInstalledApps(context).orEmpty()) }
    var isLoadingApps by remember { mutableStateOf(false) }
    val apiPref = remember { context.getSharedPreferences("api", Context.MODE_PRIVATE) }
    val usesVirtualDisplay by SharedState.usesVirtualDisplay.collectAsStateWithLifecycle()
    val modelsData by ModelConfigRepository.data.collectAsStateWithLifecycle()

    var overlayPermission by remember {
        mutableStateOf(android.provider.Settings.canDrawOverlays(context))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayPermission = android.provider.Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            (context as ComponentActivity).finish()
                        }, colors = IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = 0.1f
                            )
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }, containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().wrapContentSize(Alignment.Center).padding(innerPadding)
                .padding(horizontal = 30.dp).imePadding().verticalScroll(scrollState)
        ) {
            SmallTitle(stringResource(R.string.general_section))
            var overlayEnabled by remember {
                mutableStateOf(
                    apiPref.getBoolean(
                        "overlayEnabled", true
                    )
                )
            }

            SwitchRow(
                stringResource(R.string.floating_window), overlayEnabled, {
                    overlayEnabled = it
                    apiPref.edit { putBoolean("overlayEnabled", it) }
                    context.sendBroadcast(Intent("ACTION_UPDATE_FLOATING_STATE").apply {
                        putExtra("enabled", it)
                    })
                }, vibrator
            )
            AnimatedVisibility(
                visible = overlayEnabled && !overlayPermission,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.size(8.dp))
                    Column(
                        Modifier.clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Text(stringResource(R.string.overlay_permission_not_granted))
                        Text(
                            stringResource(R.string.overlay_permission_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row {
                            Spacer(Modifier.weight(1f))
                            TextButton({
                                try {
                                    val intent = Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        "package:${context.packageName}".toUri()
                                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                                    context.startActivity(intent)
                                } catch (_: Exception) {
                                }
                            }) { Text(stringResource(R.string.grant_permission)) }
                        }
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            SwitchRow(
                stringResource(R.string.virtual_screen), usesVirtualDisplay, {
                    setVirtualDisplayEnabled(it, context)
                }, vibrator
            )
            AnimatedVisibility(
                visible = !usesVirtualDisplay && !SharedState.imeLst.contains("com.android.adbkeyboard/.AdbIME"),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.size(8.dp))
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Text(stringResource(R.string.adb_keyboard_required_title))
                        Text(
                            stringResource(R.string.adb_keyboard_required_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row {
                            Spacer(Modifier.weight(1f))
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
                            }) { Text(stringResource(R.string.go_to_download)) }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = !usesVirtualDisplay,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.size(8.dp))
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Text(stringResource(R.string.adb_keyboard_stuck_title))
                        Text(
                            stringResource(R.string.adb_keyboard_stuck_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            CardEntry(
                stringResource(R.string.ignored_layout_apps_title),
                stringResource(R.string.ignored_layout_apps_desc)
            ) {
                showAppSelector = true
                clickVibrate(vibrator)
            }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                val appContext = context.applicationContext
                Looper.myQueue().addIdleHandler {
                    preloadAppsInBackground(appContext, includeAiApps = false)
                    false
                }
            }
            LaunchedEffect(showAppSelector) {
                if (showAppSelector) {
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
            if (showAppSelector) {
                AppSelectorDialog(
                    apps = installedApps,
                    onDismiss = { showAppSelector = false },
                    onAppSelected = { _ -> },
                    showSwitch = true,
                    isLoading = isLoadingApps
                )
            }
            SmallTitle("AI API")
            val activeModelName = modelsData.activeModel?.name?.takeIf { it.isNotBlank() }
                ?: SharedState.model.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.not_configured)
            CardEntry(
                text = stringResource(R.string.model_provider), desc = activeModelName
            ) {
                clickVibrate(vibrator)
                onOpenProviderList()
            }
            Spacer(Modifier.size(16.dp))
        }
    }
}