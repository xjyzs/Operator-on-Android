package com.xjyzs.operator.utils.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xjyzs.operator.utils.execute.BitmapEditor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream

interface OverlayController {
    suspend fun <T> withHidden(block: suspend () -> T): T
    suspend fun <T> withTouchThroughEnabled(block: suspend () -> T): T
    fun disableTouchThrough()
}

object SharedState {
    var ime = ""

    // 用户设置
    var apiUrl by mutableStateOf("")
    var apiKey by mutableStateOf("")
    var model by mutableStateOf("")
    var reasoningEffort by mutableStateOf<String?>(null)
    val _usesVirtualDisplay = MutableStateFlow(true)
    val usesVirtualDisplay = _usesVirtualDisplay.asStateFlow()

    // 其他
    lateinit var appContext: Context

    val imeLst = mutableStateListOf<String>()

    @Volatile
    var overlay: OverlayController? = null

    lateinit var apiPref: SharedPreferences

    fun init(context: Context) {
        if (::apiPref.isInitialized) return
        appContext = context.applicationContext
        apiPref = appContext.getSharedPreferences("api", Context.MODE_PRIVATE)
        _usesVirtualDisplay.value = apiPref.getBoolean("usesVirtualDisplay", true)
        ModelConfigRepository.init(appContext)
    }

    fun updateApiUrl(url: String) {
        apiUrl = buildChatCompletionsUrl(url)
    }

    suspend fun <T> withOverlayHidden(block: suspend () -> T): T =
        overlay?.withHidden(block) ?: block()

    suspend fun <T> withTouchThroughEnabled(block: suspend () -> T): T =
        overlay?.withTouchThroughEnabled(block) ?: block()

    fun disableTouchThrough() {
        overlay?.disableTouchThrough()
    }

    fun isIgnoreAppLayout(packageName: String): Boolean {
        return appContext.getSharedPreferences("ignored_layout_apps", Context.MODE_PRIVATE)
            .getBoolean(packageName, false)
    }
}

data class ToolCall(val id: String, val name: String, val arguments: String)

fun List<ChatMessage>.toApiMessages(system: String): List<Map<String, Any?>> {
    val sendIds = imageIdsToSend()

    val out = ArrayList<Map<String, Any?>>(size + 1)
    out += mapOf("role" to "system", "content" to system)
    for (m in this) when (m.role) {
        Role.USER -> {
            val imgs = if (m.id in sendIds) {
                m.inlineImages.map { item ->
                    if (item.marker != null || item.drawRuler) {
                        annotateImage(item.dataUrl, item.marker, item.drawRuler)
                    } else item.dataUrl
                }
            } else emptyList()
            when {
                imgs.isNotEmpty() -> {
                    val parts = ArrayList<Map<String, Any?>>(imgs.size + 1)
                    if (m.text.isNotBlank()) {
                        parts += mapOf("type" to "text", "text" to m.text)
                    }
                    for (img in imgs) {
                        parts += mapOf("type" to "image_url", "image_url" to mapOf("url" to img))
                    }
                    out += mapOf("role" to "user", "content" to parts)
                }

                m.text.isNotBlank() -> out += mapOf("role" to "user", "content" to m.text)
            }
        }

        Role.ASSISTANT -> if (m.text.isNotBlank() || !m.reasoningContent.isNullOrBlank() || m.toolCalls.isNotEmpty()) out += buildMap {
            put("role", "assistant")
            put("content", m.text)
            if (!m.reasoningContent.isNullOrBlank()) put(
                "reasoning_content", m.reasoningContent
            )
            if (m.toolCalls.isNotEmpty()) put("tool_calls", m.toolCalls.map {
                mapOf(
                    "id" to it.id,
                    "type" to "function",
                    "function" to mapOf("name" to it.name, "arguments" to it.arguments)
                )
            })
        }

        Role.TOOL -> out += mapOf(
            "role" to "tool", "tool_call_id" to m.toolCallId, "content" to m.text
        )
    }
    return out
}

private fun ChatMessage.hasImage() = inlineImages.isNotEmpty()

/** 在发给 AI 的图片上绘制坐标标尺与点击/滑动标识，不修改内存中保存的原图 */
internal fun annotateImage(
    dataUrl: String,
    marker: ImageMarker? = null,
    drawRuler: Boolean = false
): String {
    if (marker == null && !drawRuler) return dataUrl
    val b64 = dataUrl.substringAfter("base64,")
    val bytes = Base64.decode(b64, Base64.DEFAULT)
    val opts = BitmapFactory.Options().apply {
        inMutable = true
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return dataUrl
    var bitmap = decoded
    return try {
        if (!bitmap.isMutable) {
            bitmap = decoded.copy(Bitmap.Config.ARGB_8888, true) ?: return dataUrl
            decoded.recycle()
        }
        val kWidth = bitmap.width / 999f
        val kHeight = bitmap.height / 999f
        val dpi = DisplayMetricsStore.densityDpi.takeIf { it > 0 } ?: 480
        val pxPerDp = ((dpi / 160f) * (dpi / 720f)).coerceAtLeast(0.5f)
        val canvas = Canvas(bitmap)
        if (drawRuler) {
            BitmapEditor.drawRuler(
                canvas = canvas,
                width = bitmap.width,
                height = bitmap.height,
                pxPerDp = pxPerDp
            )
        }
        when (marker) {
            is ImageMarker.Swipe -> BitmapEditor.drawSwipeArrow(
                canvas = canvas,
                x1 = marker.x1 * kWidth,
                y1 = marker.y1 * kHeight,
                x2 = marker.x2 * kWidth,
                y2 = marker.y2 * kHeight,
                pxPerDp = pxPerDp
            )

            is ImageMarker.Tap -> BitmapEditor.drawTapReticle(
                canvas = canvas, cx = marker.x * kWidth, cy = marker.y * kHeight, pxPerDp = pxPerDp
            )

            null -> Unit
        }
        val bos = ByteArrayOutputStream(bytes.size)
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bos)
        "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) {
        dataUrl
    } finally {
        bitmap.recycle()
    }
}

/** 本次请求需要携带图片的 USER 消息 id（不留存历史截图，仅在需要返回截图时发送最新截图） */
fun List<ChatMessage>.imageIdsToSend(): Set<Long> {
    val last = lastOrNull() ?: return emptySet()
    return if (last.role == Role.USER && last.hasImage()) setOf(last.id) else emptySet()
}
