package com.xjyzs.operator.utils.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import androidx.datastore.dataStore
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.xjyzs.operator.utils.sharedGson
import com.xjyzs.operator.utils.sharedOkHttpClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

val DEFAULT_REASONING_TIERS = listOf("off", "low", "medium", "high")
val EXTRA_REASONING_PRESETS = listOf("xhigh", "max", "minimal")
const val REASONING_DEFAULT_KEY = "默认"

data class ModelConfig(
    @SerializedName("id") val id: String = UUID.randomUUID().toString(),
    @SerializedName("name") val name: String = "",
    @SerializedName("reasoningEnabled") val reasoningEnabled: Boolean = false,
    @SerializedName("reasoningTiers") val reasoningTiers: List<String> = DEFAULT_REASONING_TIERS,
    @SerializedName("selectedTier") val selectedTier: String? = null
)

data class ProviderConfig(
    @SerializedName("id") val id: String = UUID.randomUUID().toString(),
    @SerializedName("name") val name: String = "",
    @SerializedName("baseUrl") val baseUrl: String = "",
    @SerializedName("apiKey") val apiKey: String = "",
    @SerializedName("models") val models: List<ModelConfig> = emptyList()
)

data class ModelsStoreData(
    @SerializedName("providers") val providers: List<ProviderConfig> = emptyList(),
    @SerializedName("activeProviderId") val activeProviderId: String? = null,
    @SerializedName("activeModelId") val activeModelId: String? = null
) {
    val activeProvider: ProviderConfig?
        get() = providers.firstOrNull { it.id == activeProviderId }

    val activeModel: ModelConfig?
        get() = activeProvider?.models?.firstOrNull { it.id == activeModelId }
}

@Suppress("USELESS_ELVIS")
internal fun ModelsStoreData.normalize(): ModelsStoreData {
    val safeProviders = (providers ?: emptyList()).map { p ->
        val safeModels = (p.models ?: emptyList()).map { m ->
            ModelConfig(
                id = m.id ?: UUID.randomUUID().toString(),
                name = m.name ?: "",
                reasoningEnabled = m.reasoningEnabled,
                reasoningTiers = m.reasoningTiers ?: DEFAULT_REASONING_TIERS,
                selectedTier = m.selectedTier
            )
        }
        ProviderConfig(
            id = p.id ?: UUID.randomUUID().toString(),
            name = p.name ?: "",
            baseUrl = p.baseUrl ?: "",
            apiKey = p.apiKey ?: "",
            models = safeModels
        )
    }
    return ModelsStoreData(
        providers = safeProviders,
        activeProviderId = activeProviderId,
        activeModelId = activeModelId
    )
}

object ModelsSerializer : Serializer<ModelsStoreData> {
    private val prettyGson = GsonBuilder().setPrettyPrinting().create()

    override val defaultValue: ModelsStoreData = ModelsStoreData()

    override suspend fun readFrom(input: InputStream): ModelsStoreData {
        return try {
            val text = input.readBytes().decodeToString()
            if (text.isBlank()) defaultValue
            else (sharedGson.fromJson(text, ModelsStoreData::class.java)
                ?: defaultValue).normalize()
        } catch (_: Exception) {
            defaultValue
        }
    }

    override suspend fun writeTo(t: ModelsStoreData, output: OutputStream) {
        val json = prettyGson.toJson(t)
        output.write(json.encodeToByteArray())
    }
}

private val Context.modelsDataStore: DataStore<ModelsStoreData> by dataStore(
    fileName = "models.json", serializer = ModelsSerializer
)

object ModelConfigRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private val _data = MutableStateFlow(ModelsStoreData())
    val data: StateFlow<ModelsStoreData> = _data.asStateFlow()

    @Volatile
    private var initialized = false
    private val loadedDeferred = CompletableDeferred<Unit>()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            appContext = context.applicationContext
            scope.launch {
                appContext.modelsDataStore.data.collect { resolved ->
                    _data.value = resolved
                    syncToSharedState(resolved)
                    if (!loadedDeferred.isCompleted) {
                        loadedDeferred.complete(Unit)
                    }
                }
            }
        }
    }

    suspend fun awaitLoaded() {
        loadedDeferred.await()
    }

    private fun syncToSharedState(storeData: ModelsStoreData) {
        val provider = storeData.activeProvider
        val model = storeData.activeModel
        SharedState.updateApiUrl(provider?.baseUrl ?: "")
        SharedState.apiKey = provider?.apiKey ?: ""
        SharedState.model = model?.name ?: ""
        SharedState.reasoningEffort = model?.let { m ->
            if (m.reasoningEnabled) {
                m.selectedTier?.trim()?.takeIf { it.isNotEmpty() && it != REASONING_DEFAULT_KEY }
            } else null
        }
    }

    suspend fun upsertProvider(provider: ProviderConfig, activateIfNone: Boolean = true) {
        appContext.modelsDataStore.updateData { current ->
            val exists = current.providers.any { it.id == provider.id }
            val newProviders = if (exists) {
                current.providers.map { if (it.id == provider.id) provider else it }
            } else {
                current.providers + provider
            }

            var newActiveProviderId = current.activeProviderId
            var newActiveModelId = current.activeModelId

            // If active model belonged to this provider and was removed, repair active selection
            if (newActiveProviderId == provider.id) {
                val stillExists = provider.models.any { it.id == newActiveModelId }
                if (!stillExists) {
                    newActiveModelId = provider.models.firstOrNull()?.id
                }
            }

            // Ensure valid active model if none is currently active
            val hasValidActive = newProviders.any { p ->
                p.id == newActiveProviderId && p.models.any { m -> m.id == newActiveModelId }
            }
            if (!hasValidActive && activateIfNone) {
                val targetProvider = if (provider.models.isNotEmpty()) provider
                else newProviders.firstOrNull { it.models.isNotEmpty() }
                newActiveProviderId = targetProvider?.id
                newActiveModelId = targetProvider?.models?.firstOrNull()?.id
            }

            current.copy(
                providers = newProviders,
                activeProviderId = newActiveProviderId,
                activeModelId = newActiveModelId
            )
        }
    }

    suspend fun deleteProvider(providerId: String) {
        appContext.modelsDataStore.updateData { current ->
            val newProviders = current.providers.filterNot { it.id == providerId }
            if (current.activeProviderId == providerId) {
                val fallbackProvider = newProviders.firstOrNull { it.models.isNotEmpty() }
                    ?: newProviders.firstOrNull()
                current.copy(
                    providers = newProviders,
                    activeProviderId = fallbackProvider?.id,
                    activeModelId = fallbackProvider?.models?.firstOrNull()?.id
                )
            } else {
                current.copy(providers = newProviders)
            }
        }
    }

    suspend fun setActiveModel(providerId: String, modelId: String) {
        appContext.modelsDataStore.updateData { current ->
            val provider =
                current.providers.firstOrNull { it.id == providerId } ?: return@updateData current
            if (provider.models.none { it.id == modelId }) return@updateData current
            current.copy(activeProviderId = providerId, activeModelId = modelId)
        }
    }

    suspend fun setModelReasoningTier(providerId: String, modelId: String, selectedTier: String?) {
        appContext.modelsDataStore.updateData { current ->
            var changed = false
            val newProviders = current.providers.map { p ->
                if (p.id != providerId) p
                else {
                    val newModels = p.models.map { m ->
                        if (m.id != modelId) m
                        else {
                            changed = true
                            m.copy(selectedTier = selectedTier)
                        }
                    }
                    if (changed) p.copy(models = newModels) else p
                }
            }
            if (!changed) current else current.copy(providers = newProviders)
        }
    }
}

fun buildChatCompletionsUrl(baseUrl: String): String {
    val trimmed = baseUrl.trim()
    if (trimmed.isEmpty()) return ""
    return when {
        trimmed.endsWith("chat/completions") -> trimmed
        trimmed.endsWith("chat/completions/") -> trimmed.dropLast(1)
        trimmed.endsWith("/") -> "${trimmed}chat/completions"
        else -> "$trimmed/chat/completions"
    }
}

fun buildModelsUrl(baseUrl: String): String {
    val trimmed = baseUrl.trim()
    if (trimmed.isEmpty()) return ""
    return when {
        trimmed.endsWith("chat/completions/") -> trimmed.dropLast(17) + "models"
        trimmed.endsWith("chat/completions") -> trimmed.dropLast(16) + "models"
        trimmed.endsWith("/") -> "${trimmed}models"
        else -> "$trimmed/models"
    }
}

suspend fun fetchRemoteModels(baseUrl: String, apiKey: String): Result<List<String>> =
    withContext(Dispatchers.IO) {
        runCatching {
            val url = buildModelsUrl(baseUrl)
            if (url.isBlank()) {
                throw IllegalArgumentException("API Base URL is empty")
            }
            val requestBuilder = Request.Builder().url(url)
            if (apiKey.isNotBlank()) {
                requestBuilder.addHeader("Authorization", "Bearer ${apiKey.trim()}")
            }
            sharedOkHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                val bodyString = response.body.string()
                if (!response.isSuccessful) {
                    val errorMsg = runCatching {
                        val errObj = JsonParser.parseString(bodyString).asJsonObject
                        errObj.getAsJsonObject("error")?.get("message")?.asString
                    }.getOrNull()
                    throw IOException(
                        errorMsg?.takeIf { it.isNotBlank() }
                        ?: "HTTP ${response.code}: ${
                            bodyString.ifBlank { response.message }.take(300)
                        }"
                    )
                }
                val json = JsonParser.parseString(bodyString).asJsonObject
                val dataArray = json.getAsJsonArray("data")
                val result = mutableListOf<String>()
                if (dataArray != null) {
                    for (element in dataArray) {
                        val id = element.asJsonObject.get("id")?.takeIf { !it.isJsonNull }?.asString
                        if (!id.isNullOrBlank()) result.add(id)
                    }
                } else {
                    val modelsArray = json.getAsJsonArray("models")
                    if (modelsArray != null) {
                        for (element in modelsArray) {
                            val obj = element.asJsonObject
                            val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asString
                                ?: obj.get("name")?.takeIf { !it.isJsonNull }?.asString
                            if (!id.isNullOrBlank()) result.add(id)
                        }
                    }
                }
                result.distinct()
            }
        }
    }
