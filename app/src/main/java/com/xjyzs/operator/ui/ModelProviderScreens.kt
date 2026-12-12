package com.xjyzs.operator.ui

import android.os.Vibrator
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xjyzs.operator.R
import com.xjyzs.operator.utils.clickVibrate
import com.xjyzs.operator.utils.data.DEFAULT_REASONING_TIERS
import com.xjyzs.operator.utils.data.EXTRA_REASONING_PRESETS
import com.xjyzs.operator.utils.data.ModelConfig
import com.xjyzs.operator.utils.data.ModelConfigRepository
import com.xjyzs.operator.utils.data.ModelsStoreData
import com.xjyzs.operator.utils.data.ProviderConfig
import com.xjyzs.operator.utils.data.REASONING_DEFAULT_KEY
import com.xjyzs.operator.utils.data.fetchRemoteModels
import com.xjyzs.operator.utils.ui.SmallTextField
import com.xjyzs.operator.utils.ui.SwitchRow
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun ProviderListScreen(
    vibrator: Vibrator,
    onBack: () -> Unit,
    onAddProvider: () -> Unit,
    onEditProvider: (String) -> Unit
) {
    val modelsData by ModelConfigRepository.data.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.model_provider)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack, colors = IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f)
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
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 30.dp)
                .verticalScroll(scrollState)
        ) {
            if (modelsData.providers.isEmpty()) {
                Spacer(Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.not_configured),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                modelsData.providers.forEach { provider ->
                    val isActiveProvider = provider.id == modelsData.activeProviderId
                    val activeModel = if (isActiveProvider) modelsData.activeModel else null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                clickVibrate(vibrator)
                                onEditProvider(provider.id)
                            }
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Text(
                                text = provider.name.ifBlank { stringResource(R.string.unnamed_provider) },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = provider.baseUrl.ifBlank { stringResource(R.string.no_url_configured) },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (activeModel != null) {
                                Text(
                                    text = stringResource(
                                        R.string.current_active_prefix, activeModel.name
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                }
            }

            Spacer(Modifier.size(8.dp))
            FilledTonalButton(
                onClick = {
                    clickVibrate(vibrator)
                    onAddProvider()
                }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.add_model_provider))
            }
            Spacer(Modifier.size(24.dp))
        }
    }
}

@Composable
fun ProviderEditScreen(
    providerId: String?, vibrator: Vibrator, onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelsData by ModelConfigRepository.data.collectAsStateWithLifecycle()

    val effectiveId = remember(providerId) { providerId ?: UUID.randomUUID().toString() }
    val existingProvider = remember(providerId) {
        providerId?.let { id -> modelsData.providers.firstOrNull { it.id == id } }
    }

    var name by remember(effectiveId) { mutableStateOf(existingProvider?.name ?: "") }
    var baseUrl by remember(effectiveId) { mutableStateOf(existingProvider?.baseUrl ?: "") }
    var apiKey by remember(effectiveId) { mutableStateOf(existingProvider?.apiKey ?: "") }
    var models by remember(effectiveId) { mutableStateOf(existingProvider?.models ?: emptyList()) }
    var hasPersisted by remember(effectiveId) { mutableStateOf(existingProvider != null) }

    var selectedTab by remember(effectiveId) { mutableIntStateOf(0) }

    var isTestingConnection by remember(effectiveId) { mutableStateOf(false) }
    var testResultText by remember(effectiveId) { mutableStateOf<String?>(null) }

    var showDeleteProviderDialog by remember { mutableStateOf(false) }

    var isMultiSelect by remember(effectiveId) { mutableStateOf(false) }
    var selectedModelIds by remember(effectiveId) { mutableStateOf(emptySet<String>()) }
    var isFetchingModels by remember(effectiveId) { mutableStateOf(false) }
    var remoteModelsToPick by remember { mutableStateOf<List<String>?>(null) }
    var editingModel by remember { mutableStateOf<ModelConfig?>(null) }
    var showAddModelDialog by remember { mutableStateOf(false) }

    fun persistSnapshot(
        updatedName: String = name,
        updatedUrl: String = baseUrl,
        updatedKey: String = apiKey,
        updatedModels: List<ModelConfig> = models,
        activateIfNone: Boolean = true
    ) {
        if (hasPersisted || updatedName.isNotBlank() || updatedUrl.isNotBlank() || updatedKey.isNotBlank() || updatedModels.isNotEmpty()) {
            hasPersisted = true
            val snapshot = ProviderConfig(
                id = effectiveId,
                name = updatedName,
                baseUrl = updatedUrl,
                apiKey = updatedKey,
                models = updatedModels
            )
            scope.launch {
                ModelConfigRepository.upsertProvider(snapshot, activateIfNone = activateIfNone)
            }
        }
    }

    BackHandler(enabled = isMultiSelect) {
        isMultiSelect = false
        selectedModelIds = emptySet()
    }

    if (showDeleteProviderDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteProviderDialog = false },
            title = { Text(stringResource(R.string.delete_provider)) },
            text = { Text(stringResource(R.string.delete_provider_confirm)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteProviderDialog = false
                        scope.launch {
                            if (hasPersisted) {
                                ModelConfigRepository.deleteProvider(effectiveId)
                            }
                            onBack()
                        }
                    }, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteProviderDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            })
    }

    remoteModelsToPick?.let { fetched ->
        RemoteModelPickerDialog(
            remoteModels = fetched,
            existingModelNames = models.map { it.name }.toSet(),
            onDismiss = { remoteModelsToPick = null },
            onConfirm = { pickedNames ->
                val newModels = models + pickedNames.map { ModelConfig(name = it) }
                models = newModels
                persistSnapshot(updatedModels = newModels)
                remoteModelsToPick = null
            })
    }

    if (showAddModelDialog || editingModel != null) {
        ModelEditDialog(initial = editingModel, onDismiss = {
            showAddModelDialog = false
            editingModel = null
        }, onConfirm = { savedModel ->
            val existing = editingModel
            val newModels = if (existing == null) {
                models + savedModel
            } else {
                models.map { if (it.id == existing.id) savedModel else it }
            }
            models = newModels
            persistSnapshot(updatedModels = newModels)
            showAddModelDialog = false
            editingModel = null
        }, vibrator = vibrator)
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
                TopAppBar(
                    title = {
                    Text(
                        text = if (providerId == null && !hasPersisted) {
                        stringResource(R.string.add_model_provider)
                    } else {
                        name.ifBlank { stringResource(R.string.edit_model_provider) }
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }, navigationIcon = {
                    IconButton(
                        onClick = {
                            if (isMultiSelect) {
                                isMultiSelect = false
                                selectedModelIds = emptySet()
                            } else {
                                onBack()
                            }
                        }, colors = IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = 0.1f
                            )
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }, colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
                )
                PrimaryTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Tab(selected = selectedTab == 0, onClick = {
                        selectedTab = 0
                        isMultiSelect = false
                        selectedModelIds = emptySet()
                    }, text = { Text(stringResource(R.string.tab_config)) })
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.tab_models)) })
                }
            }
        }, containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) { innerPadding ->
        if (selectedTab == 0) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 30.dp, vertical = 16.dp)
            ) {
                TextField(
                    label = { Text(stringResource(R.string.provider_name_label)) },
                    placeholder = { Text(stringResource(R.string.provider_name_placeholder)) },
                    value = name,
                    onValueChange = {
                        name = it
                        persistSnapshot(updatedName = it)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.size(12.dp))
                TextField(
                    label = { Text(stringResource(R.string.api_base_url_label)) },
                    placeholder = { Text(stringResource(R.string.api_base_url_placeholder)) },
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        persistSnapshot(updatedUrl = it)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.size(12.dp))
                TextField(
                    label = { Text(stringResource(R.string.api_key_label)) },
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        persistSnapshot(updatedKey = it)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.size(16.dp))
                FilledTonalButton(
                    onClick = {
                        if (isTestingConnection) return@FilledTonalButton
                        clickVibrate(vibrator)
                        isTestingConnection = true
                        scope.launch {
                            val result = fetchRemoteModels(baseUrl, apiKey)
                            isTestingConnection = false
                            testResultText = result.fold(onSuccess = { list ->
                                context.getString(R.string.fetched_models_count, list.size)
                            }, onFailure = { err ->
                                err.message ?: context.getString(R.string.connection_failed)
                            })
                        }
                    },
                    enabled = !isTestingConnection,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    if (isTestingConnection) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp), strokeWidth = 2.dp
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.testing_connection))
                    } else {
                        Text(stringResource(R.string.test_connection))
                    }
                }
                AnimatedVisibility(
                    visible = testResultText != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Text(
                        text = testResultText ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)
                    )
                }

                Spacer(Modifier.weight(1f))
                Spacer(Modifier.size(24.dp))

                OutlinedButton(
                    onClick = {
                        clickVibrate(vibrator)
                        if (!hasPersisted) {
                            onBack()
                        } else {
                            showDeleteProviderDialog = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    border = BorderStroke(
                        1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                    )
                ) {
                    Text(stringResource(R.string.delete_provider))
                }
                Spacer(Modifier.size(8.dp))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                if (isMultiSelect) {
                    val allSelected = models.isNotEmpty() && selectedModelIds.size == models.size
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            isMultiSelect = false
                            selectedModelIds = emptySet()
                        }) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.cancel)
                            )
                        }
                        Text(
                            text = stringResource(R.string.selected_count, selectedModelIds.size),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            selectedModelIds = if (allSelected) {
                                emptySet()
                            } else {
                                models.map { it.id }.toSet()
                            }
                        }) {
                            Text(
                                stringResource(
                                    if (allSelected) R.string.deselect_all else R.string.select_all
                                )
                            )
                        }
                        TextButton(
                            onClick = {
                                val remaining = models.filterNot { it.id in selectedModelIds }
                                models = remaining
                                persistSnapshot(updatedModels = remaining)
                                isMultiSelect = false
                                selectedModelIds = emptySet()
                            },
                            enabled = selectedModelIds.isNotEmpty(),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text(stringResource(R.string.delete))
                        }
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            if (isFetchingModels) return@FilledTonalButton
                            clickVibrate(vibrator)
                            isFetchingModels = true
                            scope.launch {
                                val result = fetchRemoteModels(baseUrl, apiKey)
                                isFetchingModels = false
                                result.fold(onSuccess = { fetched ->
                                    if (fetched.isEmpty()) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.no_models_fetched),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        remoteModelsToPick = fetched
                                    }
                                }, onFailure = { err ->
                                    Toast.makeText(
                                        context,
                                        err.message
                                            ?: context.getString(R.string.connection_failed),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                })
                            }
                        },
                        enabled = !isFetchingModels,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        if (isFetchingModels) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp), strokeWidth = 2.dp
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.fetching_models))
                        } else {
                            Icon(
                                Icons.Default.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.fetch_remote_models))
                        }
                    }
                }

                Spacer(Modifier.size(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (models.isEmpty()) {
                        item(key = "empty_hint") {
                            Text(
                                text = stringResource(R.string.no_models_added),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp)
                            )
                        }
                    } else {
                        items(models, key = { it.id }) { model ->
                            val isActive =
                                modelsData.activeProviderId == effectiveId && modelsData.activeModelId == model.id
                            val isChecked = model.id in selectedModelIds
                            val toggleSelect = {
                                selectedModelIds = if (isChecked) {
                                    selectedModelIds - model.id
                                } else {
                                    selectedModelIds + model.id
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isMultiSelect && isChecked) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerLowest
                                        }
                                    )
                                    .combinedClickable(onClick = {
                                        if (isMultiSelect) {
                                            toggleSelect()
                                        } else {
                                            editingModel = model
                                        }
                                    }, onLongClick = {
                                        clickVibrate(vibrator)
                                        isMultiSelect = true
                                        selectedModelIds = selectedModelIds + model.id
                                    })
                                    .padding(8.dp), verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isMultiSelect) {
                                    Checkbox(
                                        checked = isChecked, onCheckedChange = { toggleSelect() })
                                } else {
                                    RadioButton(
                                        selected = isActive, onClick = {
                                            clickVibrate(vibrator)
                                            persistSnapshot(activateIfNone = true)
                                            scope.launch {
                                                ModelConfigRepository.setActiveModel(
                                                    effectiveId, model.id
                                                )
                                            }
                                        })
                                }
                                Spacer(Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(model.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (model.reasoningEnabled) {
                                        val tierDisplay =
                                            model.selectedTier?.takeIf { it.isNotBlank() && it != REASONING_DEFAULT_KEY }
                                                ?: stringResource(R.string.reasoning_tier_default)
                                        Text(
                                            text = "${stringResource(R.string.reasoning_level)}: $tierDisplay",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                if (!isMultiSelect) {
                                    Icon(
                                        Icons.Default.Edit,
                                        null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(end = 6.dp)
                                            .size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!isMultiSelect) {
                        item(key = "add_model_btn") {
                            Spacer(Modifier.size(4.dp))
                            FilledTonalButton(
                                onClick = {
                                    clickVibrate(vibrator)
                                    showAddModelDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.add_model))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteModelPickerDialog(
    remoteModels: List<String>,
    existingModelNames: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    var filter by remember { mutableStateOf("") }
    var pickedIds by remember { mutableStateOf(emptySet<String>()) }
    val filteredModels = remember(remoteModels, filter) {
        if (filter.isBlank()) remoteModels
        else remoteModels.filter { it.contains(filter.trim(), ignoreCase = true) }
    }
    val selectableFiltered = remember(filteredModels, existingModelNames) {
        filteredModels.filter { it !in existingModelNames }
    }
    val allSelectableChecked =
        selectableFiltered.isNotEmpty() && selectableFiltered.all { it in pickedIds }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.select_models_to_add)) },
        text = {
            Column(Modifier.heightIn(240.dp, 480.dp)) {
                TextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text(stringResource(R.string.search_models_hint)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            pickedIds = if (allSelectableChecked) {
                                pickedIds - selectableFiltered.toSet()
                            } else {
                                pickedIds + selectableFiltered
                            }
                        }, enabled = selectableFiltered.isNotEmpty()
                    ) {
                        Text(
                            stringResource(
                                if (allSelectableChecked) R.string.deselect_all else R.string.select_all
                            )
                        )
                    }
                }
                HorizontalDivider()
                LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    items(filteredModels, key = { it }) { modelId ->
                        val alreadyAdded = modelId in existingModelNames
                        val checked = alreadyAdded || modelId in pickedIds
                        val toggle = {
                            if (!alreadyAdded) {
                                pickedIds = if (modelId in pickedIds) {
                                    pickedIds - modelId
                                } else {
                                    pickedIds + modelId
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !alreadyAdded) { toggle() },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked,
                                onCheckedChange = null,
                                modifier = Modifier.padding(12.dp),
                                enabled = !alreadyAdded
                            )
                            Text(
                                modelId,
                                Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(remoteModels.filter { it in pickedIds })
                }, enabled = pickedIds.isNotEmpty()
            ) {
                Text(stringResource(R.string.add_selected_count, pickedIds.size))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        })
}

@Composable
private fun ModelEditDialog(
    initial: ModelConfig?,
    onDismiss: () -> Unit,
    onConfirm: (ModelConfig) -> Unit,
    vibrator: Vibrator
) {
    var modelName by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var reasoningEnabled by remember(initial) {
        mutableStateOf(initial?.reasoningEnabled ?: false)
    }
    val tiers = remember(initial) {
        mutableStateListOf<String>().apply {
            val saved = initial?.reasoningTiers
            if (saved != null) addAll(saved) else addAll(DEFAULT_REASONING_TIERS)
        }
    }
    var selectedTierIndex by remember(initial) {
        mutableIntStateOf(initial?.selectedTier?.let { sel ->
            if (sel == REASONING_DEFAULT_KEY) -1 else tiers.indexOf(sel)
        } ?: -1)
    }
    var presetCursor by remember(initial) { mutableIntStateOf(0) }

    AlertDialog(onDismissRequest = onDismiss, title = {
        Text(
            stringResource(
                if (initial == null) R.string.add_model else R.string.edit_model
            )
        )
    }, text = {
        Column {
            TextField(
                value = modelName,
                onValueChange = { modelName = it },
                label = { Text(stringResource(R.string.model_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                text = stringResource(R.string.reasoning_level),
                checked = reasoningEnabled,
                onCheckedChange = { reasoningEnabled = it },
                vibrator = vibrator
            )

            AnimatedVisibility(
                visible = reasoningEnabled,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column {
                    val scrollState = rememberScrollState()
                    var trigger by remember { mutableIntStateOf(0) }
                    LaunchedEffect(trigger) {
                        if (trigger > 0) scrollState.animateScrollTo(scrollState.maxValue)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(scrollState)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedTierIndex = -1 },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedTierIndex == -1,
                                onClick = { selectedTierIndex = -1 })
                            Text(
                                stringResource(R.string.reasoning_tier_default),
                                Modifier.padding(vertical = 3.dp)
                            )
                        }

                        tiers.forEachIndexed { index, tierValue ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selectedTierIndex == index,
                                    onClick = { selectedTierIndex = index })
                                SmallTextField(
                                    tierValue, { tiers[index] = it },
                                    Modifier
                                        .padding(vertical = 3.dp)
                                        .weight(1f)
                                        .background(
                                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                            shape = RoundedCornerShape(40)
                                        ),
                                )
                                IconButton(onClick = {
                                    tiers.removeAt(index)
                                    if (selectedTierIndex == index) {
                                        selectedTierIndex = -1
                                    } else if (selectedTierIndex > index) {
                                        selectedTierIndex--
                                    }
                                }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.delete),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = {
                            while (presetCursor < EXTRA_REASONING_PRESETS.size && EXTRA_REASONING_PRESETS[presetCursor] in tiers) {
                                presetCursor++
                            }
                            val nextTier = if (presetCursor < EXTRA_REASONING_PRESETS.size) {
                                EXTRA_REASONING_PRESETS[presetCursor++]
                            } else {
                                ""
                            }
                            tiers.add(nextTier)
                            trigger++
                        }) {
                        Icon(Icons.Default.Add, null, Modifier.size(26.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.add_tier))
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton(
            onClick = {
                val rawSelected = if (reasoningEnabled && selectedTierIndex in tiers.indices) {
                    tiers[selectedTierIndex].trim().takeIf { it.isNotEmpty() }
                } else null
                val cleanedTiers = tiers.map { it.trim() }.filter { it.isNotEmpty() }
                val result = ModelConfig(
                    id = initial?.id ?: UUID.randomUUID().toString(),
                    name = modelName.trim(),
                    reasoningEnabled = reasoningEnabled,
                    reasoningTiers = cleanedTiers,
                    selectedTier = rawSelected
                )
                onConfirm(result)
            }, enabled = modelName.isNotBlank()
        ) {
            Text(stringResource(R.string.confirm))
        }
    }, dismissButton = {
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.cancel))
        }
    })
}

@Composable
fun ModelSelectorDialog(
    modelsData: ModelsStoreData,
    vibrator: Vibrator,
    onDismiss: () -> Unit,
    onSelectModel: (providerId: String, modelId: String) -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val trimmedFilter = filter.trim()
    val groupedProviders = remember(modelsData.providers, trimmedFilter) {
        modelsData.providers.mapNotNull { provider ->
            if (provider.models.isEmpty()) return@mapNotNull null
            val matchingModels = if (trimmedFilter.isEmpty()) {
                provider.models
            } else {
                val byModel = provider.models.filter {
                    it.name.contains(trimmedFilter, ignoreCase = true)
                }
                if (byModel.isNotEmpty()) byModel
                else if (provider.name.contains(trimmedFilter, ignoreCase = true)) provider.models
                else emptyList()
            }
            if (matchingModels.isEmpty()) null else provider to matchingModels
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.select_model)) },
        text = {
            Column(Modifier.heightIn(240.dp, 480.dp)) {
                TextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text(stringResource(R.string.search_models_hint)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (filter.isNotEmpty()) {
                            IconButton(onClick = { filter = "" }) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.clear)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    if (groupedProviders.isEmpty()) {
                        item(key = "empty_models") {
                            Text(
                                text = if (modelsData.providers.all { it.models.isEmpty() }) {
                                    stringResource(R.string.not_configured)
                                } else {
                                    stringResource(R.string.no_matching_models)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp)
                            )
                        }
                    } else {
                        groupedProviders.forEach { (provider, providerModels) ->
                            item(key = "provider_${provider.id}") {
                                Text(
                                    text = provider.name.ifBlank { stringResource(R.string.unnamed_provider) },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            top = 12.dp, bottom = 4.dp, start = 4.dp, end = 4.dp
                                        )
                                )
                            }
                            items(
                                items = providerModels,
                                key = { "${provider.id}_${it.id}" }) { model ->
                                val isSelected =
                                    modelsData.activeProviderId == provider.id && modelsData.activeModelId == model.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(
                                                alpha = 0.35f
                                            )
                                            else Color.Transparent
                                        )
                                        .clickable {
                                            clickVibrate(vibrator)
                                            onSelectModel(provider.id, model.id)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = isSelected, onClick = {
                                            clickVibrate(vibrator)
                                            onSelectModel(provider.id, model.id)
                                        })
                                    Spacer(Modifier.width(4.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = model.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (model.reasoningEnabled) {
                                            val tierDisplay = model.selectedTier?.takeIf {
                                                it.isNotBlank() && it != REASONING_DEFAULT_KEY
                                            } ?: stringResource(R.string.reasoning_tier_default)
                                            Text(
                                                text = "${stringResource(R.string.reasoning_level)}: $tierDisplay",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        })
}

@Composable
fun ReasoningTierSelectorDialog(
    model: ModelConfig, vibrator: Vibrator, onDismiss: () -> Unit, onSelectTier: (String?) -> Unit
) {
    val isDefaultSelected =
        model.selectedTier.isNullOrBlank() || model.selectedTier == REASONING_DEFAULT_KEY
    val scrollState = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reasoning_level)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(scrollState)
            ) {
                Row(modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        clickVibrate(vibrator)
                        onSelectTier(null)
                    }
                    .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = isDefaultSelected, onClick = {
                            clickVibrate(vibrator)
                            onSelectTier(null)
                        })
                    Text(
                        text = stringResource(R.string.reasoning_tier_default),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }

                model.reasoningTiers.forEach { tier ->
                    val isSelected = model.selectedTier == tier
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                clickVibrate(vibrator)
                                onSelectTier(tier)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = isSelected, onClick = {
                                clickVibrate(vibrator)
                                onSelectTier(tier)
                            })
                        Text(
                            text = tier, style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        })
}
