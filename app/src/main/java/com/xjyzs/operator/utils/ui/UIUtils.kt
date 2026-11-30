package com.xjyzs.operator.utils.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Vibrator
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.CopyAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.google.gson.JsonParser
import com.xjyzs.operator.R
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.AppInfo
import com.xjyzs.operator.utils.InputControlUtils
import com.xjyzs.operator.utils.NotificationUtils
import com.xjyzs.operator.utils.RunningState
import com.xjyzs.operator.utils.clickVibrate
import com.xjyzs.operator.utils.getCachedAppIcon
import com.xjyzs.operator.utils.loadAppIcon
import com.xjyzs.operator.utils.data.BranchInfo
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.DisplayMetricsStore
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.data.SharedState.ime
import com.xjyzs.operator.utils.data.ToolCall
import com.xjyzs.operator.utils.execute.ShellExecutor
import com.xjyzs.operator.utils.restoreImeOnLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

private val virtualDisplaySwitchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val virtualDisplaySwitchMutex = Mutex()

fun setVirtualDisplayEnabled(enabled: Boolean, context: Context) {
    val appContext = context.applicationContext
    SharedState._usesVirtualDisplay.value = enabled
    SharedState.apiPref.edit { putBoolean("usesVirtualDisplay", enabled) }
    virtualDisplaySwitchScope.launch {
        virtualDisplaySwitchMutex.withLock {
            val state = AgentController.runningState.value
            if (state != RunningState.STOP) {
                if (state == RunningState.TAKE_OVER) {
                    AgentController.stopAndWait()
                } else {
                    mainButtonAction("", ShellExecutor.getInstance(), appContext, {}, {})
                    AgentController.awaitStopped()
                }
            }
            if (!SharedState._usesVirtualDisplay.value) {
                InputControlUtils.releaseVirtualDisplay()
            }
        }
        restoreImeOnLaunch()
    }
}

suspend fun mainButtonAction(
    text: String,
    suInstance: ShellExecutor,
    context: Context,
    clearTextField: () -> Unit,
    clearInputFocusAndAwait: suspend () -> Unit,
    branchParentId: Long? = null
) {
    when (AgentController.runningState.value) {
        RunningState.STOP, RunningState.TAKE_OVER -> {
            if (text.isBlank() && AgentController.runningState.value == RunningState.STOP) return
            clearInputFocusAndAwait()
            if (SharedState._usesVirtualDisplay.value && InputControlUtils.displayId == -1) {
                withContext(Dispatchers.IO) {
                    InputControlUtils.init(context.applicationContext)
                    InputControlUtils.createVirtualDisplay(
                        DisplayMetricsStore.width,
                        DisplayMetricsStore.height,
                        DisplayMetricsStore.densityDpi
                    )
                }
                delay(500.milliseconds)
            }
            clearTextField()
            AgentController.send(text, branchParentId)
            if (!SharedState._usesVirtualDisplay.value) {
                withContext(Dispatchers.IO) { suInstance.execute("ime set com.android.adbkeyboard/.AdbIME") }
            }
            NotificationUtils.resetTimer()
            NotificationUtils.update(
                context,
                context.getString(R.string.executing),
                context.getString(R.string.executing)
            )
        }

        else -> AgentController.stop()
    }
}

fun parseContent(rawText: String): ParsedMessage {
    val userTaskRegex = Regex("<user_task>(.*?)</user_task>", RegexOption.DOT_MATCHES_ALL)
    val screenLayoutRegex =
        Regex("<screen_layout>(.*?)</screen_layout>", RegexOption.DOT_MATCHES_ALL)

    val userTask = userTaskRegex.find(rawText)?.groupValues?.get(1)?.trim().orEmpty()
    val screenLayout = screenLayoutRegex.find(rawText)?.groupValues?.get(1)?.trim().orEmpty()

    return ParsedMessage(userTask, screenLayout)
}

@Composable
fun BranchSwitcher(
    branchIndex: Int,
    branchCount: Int,
    isMainScreen: Boolean,
    onSwitchBranch: (Int) -> Unit,
    modifier: Modifier = Modifier,
    vibrator: Vibrator? = null
) {
    if (branchCount < 2) return
    Row(
        modifier = modifier, verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = {
                vibrator?.let { clickVibrate(it) }
                onSwitchBranch(-1)
            },
            enabled = branchIndex > 1,
            modifier = Modifier.size(if (isMainScreen) 28.dp else 22.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ArrowBackIosNew,
                contentDescription = stringResource(R.string.previous_branch),
                modifier = Modifier.size(if (isMainScreen) 14.dp else 11.dp)
            )
        }
        Text(
            "$branchIndex / $branchCount",
            style = if (isMainScreen) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        IconButton(
            onClick = {
                vibrator?.let { clickVibrate(it) }
                onSwitchBranch(1)
            },
            enabled = branchIndex < branchCount,
            modifier = Modifier.size(if (isMainScreen) 28.dp else 22.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                contentDescription = stringResource(R.string.next_branch),
                modifier = Modifier.size(if (isMainScreen) 14.dp else 11.dp)
            )
        }
    }
}

@Composable
fun UserItem(
    text: String,
    isMainScreen: Boolean = false,
    branchIndex: Int = 1,
    branchCount: Int = 1,
    onSwitchBranch: ((Int) -> Unit)? = null,
    onEdit: ((String) -> Unit)? = null,
    vibrator: Vibrator? = null
) {
    val parsed = remember(text) { parseContent(text) }
    val context = LocalContext.current
    if (parsed.userTask.isNotEmpty()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row {
                Spacer(Modifier.weight(1f))
                var showMenu by remember { mutableStateOf(false) }
                Box {
                    Box(
                        Modifier
                            .clip(
                                RoundedCornerShape(
                                    topStart = 16.dp,
                                    topEnd = 16.dp,
                                    bottomStart = 16.dp,
                                    bottomEnd = 2.dp
                                )
                            )
                            .background(color = MaterialTheme.colorScheme.surfaceContainerHighest)
                            .combinedClickable(onClick = {}, onLongClick = {
                                vibrator?.let { clickVibrate(it) }
                                showMenu = true
                            })
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        Text(
                            parsed.userTask,
                            style = if (isMainScreen) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem({
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CopyAll, null, Modifier.size(16.dp))
                                Text(stringResource(R.string.copy), Modifier.padding(start = 8.dp))
                            }
                        }, onClick = {
                            showMenu = false
                            val cm =
                                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("text", parsed.userTask))
                        })
                        if (onEdit != null) {
                            DropdownMenuItem({
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                                    Text(
                                        stringResource(R.string.edit),
                                        Modifier.padding(start = 8.dp)
                                    )
                                }
                            }, onClick = {
                                showMenu = false
                                onEdit(parsed.userTask)
                            })
                        }
                    }
                }
            }
            if (branchCount >= 2 && onSwitchBranch != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    BranchSwitcher(
                        branchIndex = branchIndex,
                        branchCount = branchCount,
                        isMainScreen = isMainScreen,
                        onSwitchBranch = onSwitchBranch,
                        vibrator = vibrator
                    )
                }
            }
        }
    }
    var expanded by remember { mutableStateOf(false) }
    if (parsed.screenLayout.isNotEmpty()) {
        val style =
            if (isMainScreen) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable { expanded = !expanded }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.PhoneAndroid,
                    null,
                    Modifier.size(if (isMainScreen) 16.dp else 12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.screen_layout_length, parsed.screenLayout.length),
                    style = style,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (expanded) SelectionContainer {
                Text(
                    parsed.screenLayout,
                    style = style,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (parsed.userTask.isEmpty() && branchCount >= 2 && onSwitchBranch != null) {
        BranchSwitcher(
            branchIndex = branchIndex,
            branchCount = branchCount,
            isMainScreen = isMainScreen,
            onSwitchBranch = onSwitchBranch,
            vibrator = vibrator
        )
    }
}

fun String.findLastNonBlankLine(): String? {
    val lastCharIndex = indexOfLast { !it.isWhitespace() }
    if (lastCharIndex == -1) return null
    val lineEnd = indexOfAny(
        charArrayOf('\n', '\r'), startIndex = lastCharIndex
    ).let { if (it == -1) length else it }
    val lineStart = lastIndexOfAny(
        charArrayOf('\n', '\r'), startIndex = lastCharIndex
    ).let { if (it == -1) 0 else it + 1 }
    return substring(lineStart, lineEnd)
}

@Composable
fun AssistantReasoningItem(text: String, isMainScreen: Boolean = false) {
    val style =
        if (isMainScreen) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable { expanded = !expanded }) {
        if (!expanded) {
            val displayTxt = remember(text) { text.findLastNonBlankLine() }
            if (displayTxt != null) Text(
                displayTxt,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ToolCallItem(call: ToolCall, result: String?, isMainScreen: Boolean = false) {
    if (call.name == "finish" || call.name == "take_over") {
        val args = runCatching { JsonParser.parseString(call.arguments).asJsonObject }.getOrNull()
        val message = args?.get("message")?.asString
        if (message != null) {
            Text(message)
            return
        }
    }
    var expanded by remember { mutableStateOf(false) }
    val isError = result?.startsWith("error") == true
    val fontColor =
        if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val style =
        if (isMainScreen) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                result == null -> LoadingIndicator(Modifier.size(12.dp))
                isError -> Icon(
                    Icons.Default.Error,
                    null,
                    Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.error
                )

                result == "skipped" -> Text(
                    "–", color = MaterialTheme.colorScheme.onSurfaceVariant, style = style
                )

                else -> Icon(
                    ImageVector.vectorResource(R.drawable.ic_tool_call),
                    null,
                    if (isMainScreen) Modifier.size(16.dp) else Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                call.display(),
                style = style,
                fontFamily = FontFamily.Monospace,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                color = fontColor
            )
        }
        if (expanded && result != null) {
            Text(result, style = style, color = fontColor)
        }
    }
}


@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppSelectorDialog(
    apps: List<AppInfo>,
    onDismiss: () -> Unit,
    onAppSelected: (AppInfo) -> Unit,
    showSwitch: Boolean = false,
    isLoading: Boolean = false
) {
    val context = LocalContext.current
    val ignoredAppsPref = context.getSharedPreferences("ignored_layout_apps", Context.MODE_PRIVATE)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.95f)
        ) {
            if (isLoading && apps.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
            } else {
                var filter by remember { mutableStateOf("") }
                val initialIgnoredSet = remember(apps, showSwitch) {
                    if (showSwitch) {
                        apps.asSequence()
                            .filter { SharedState.isIgnoreAppLayout(it.packageName) }
                            .map { it.packageName }
                            .toSet()
                    } else {
                        emptySet()
                    }
                }
                val displayApps = remember(apps, showSwitch, initialIgnoredSet) {
                    if (showSwitch) {
                        apps.sortedByDescending { it.packageName in initialIgnoredSet }
                    } else {
                        apps
                    }
                }
                val filteredApps = remember(displayApps, filter) {
                    if (filter.isBlank()) displayApps
                    else displayApps.filter { it.name.contains(filter, ignoreCase = true) }
                }
                Column {
                    TextField(
                        filter,
                        { filter = it },
                        Modifier
                            .fillMaxWidth()
                            .padding(8.dp)
                            .semantics { contentDescription = "app_search_input" },
                        leadingIcon = { Icon(Icons.Default.Search, null) })
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(
                            filteredApps,
                            key = { it.packageName }) { app ->
                            val isIgnored =
                                remember(app.packageName) {
                                    mutableStateOf(
                                        SharedState.isIgnoreAppLayout(
                                            app.packageName
                                        )
                                    )
                                }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (showSwitch) {
                                            isIgnored.value = !isIgnored.value
                                            ignoredAppsPref.edit {
                                                putBoolean(
                                                    app.packageName, isIgnored.value
                                                )
                                            }
                                        } else {
                                            onAppSelected(app)
                                        }
                                    }
                                    .padding(vertical = 4.dp)) {
                                Box(modifier = Modifier.weight(1f)) {
                                    AppListItem(app = app, onClick = null)
                                }
                                if (showSwitch) {
                                    Switch(
                                        checked = isIgnored.value,
                                        onCheckedChange = null,
                                        modifier = Modifier.padding(end = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppListItem(app: AppInfo, onClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val iconSizePx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val iconBitmap by produceState(
        initialValue = getCachedAppIcon(app.packageName),
        key1 = app.packageName
    ) {
        if (value == null) {
            value = loadAppIcon(context, app, iconSizePx)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val bmp = iconBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = app.name,
                modifier = Modifier.size(48.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

fun Drawable.toComposeImageBitmap(): ImageBitmap {
    if (this is BitmapDrawable && this.bitmap != null) {
        return this.bitmap.asImageBitmap()
    }
    val width = if (intrinsicWidth > 0) intrinsicWidth else 100
    val height = if (intrinsicHeight > 0) intrinsicHeight else 100
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bitmap.asImageBitmap()
}

@Stable
class ChatAutoScrollState {
    var shouldAutoScroll by mutableStateOf(true)
    internal var isProgrammaticScroll = false
}

@Composable
fun rememberChatAutoScrollState(): ChatAutoScrollState = remember { ChatAutoScrollState() }

@Composable
fun ChatAutoScrollEffect(
    lazyListState: LazyListState,
    autoScrollState: ChatAutoScrollState,
    visibleMessages: List<ChatMessage>,
    toolResults: Map<String, String>,
    branchInfoMap: Map<Long, BranchInfo>
) {
    val currentAnchorIndex by rememberUpdatedState(visibleMessages.size)

    suspend fun scrollToBottom(anchorIndex: Int) {
        if (anchorIndex <= 0) return
        autoScrollState.isProgrammaticScroll = true
        try {
            lazyListState.scrollToItem(anchorIndex)
        } finally {
            autoScrollState.isProgrammaticScroll = false
        }
    }

    LaunchedEffect(lazyListState, autoScrollState) {
        snapshotFlow {
            Triple(
                lazyListState.isScrollInProgress,
                lazyListState.canScrollForward,
                lazyListState.layoutInfo.totalItemsCount
            )
        }.collect { (inProgress, canScrollForward, totalItems) ->
            if (autoScrollState.isProgrammaticScroll) return@collect
            if (totalItems == 0 || !canScrollForward) {
                autoScrollState.shouldAutoScroll = true
            } else if (inProgress) {
                autoScrollState.shouldAutoScroll = false
            }
        }
    }

    val lastVisibleMsg = visibleMessages.lastOrNull()
    val lastToolResults = remember(lastVisibleMsg, toolResults) {
        lastVisibleMsg?.toolCalls?.map { toolResults[it.id] }
    }
    val lastBranchInfo = lastVisibleMsg?.let { branchInfoMap[it.id] }

    LaunchedEffect(visibleMessages.size, lastVisibleMsg, lastToolResults, lastBranchInfo) {
        if (visibleMessages.isNotEmpty() && autoScrollState.shouldAutoScroll && !lazyListState.isScrollInProgress) {
            scrollToBottom(visibleMessages.size)
        }
    }

    LaunchedEffect(lazyListState, autoScrollState) {
        snapshotFlow { lazyListState.layoutInfo.viewportSize.height }
            .distinctUntilChanged()
            .collect { viewportHeight ->
                if (viewportHeight > 0 && currentAnchorIndex > 0 &&
                    autoScrollState.shouldAutoScroll && !lazyListState.isScrollInProgress
                ) {
                    scrollToBottom(currentAnchorIndex)
                }
            }
    }
}
