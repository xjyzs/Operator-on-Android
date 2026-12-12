package com.xjyzs.operator.utils.ui

import android.os.Vibrator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import com.xjyzs.operator.utils.data.BranchInfo
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.Role
import com.xjyzs.operator.utils.data.ToolCall

@Composable
fun OverlayMessageItem(
    msg: ChatMessage,
    toolResults: Map<String, String>,
    branchInfo: BranchInfo? = null,
    onSwitchBranch: ((Long, Int) -> Unit)? = null,
    vibrator: Vibrator? = null
) {
    when (msg.role) {
        Role.USER -> UserItem(
            text = msg.text,
            isMainScreen = false,
            branchIndex = branchInfo?.index ?: 1,
            branchCount = branchInfo?.count ?: 1,
            onSwitchBranch = onSwitchBranch?.let { fn -> { delta -> fn(msg.id, delta) } },
            vibrator = vibrator
        )

        Role.ASSISTANT -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (msg.reasoningContent?.isNotBlank()
                    ?: false
            ) AssistantReasoningItem(msg.reasoningContent)
            if (msg.text.isNotBlank()) Text(msg.text)
            msg.toolCalls.forEach { ToolCallItem(it, toolResults[it.id]) }
            if ((branchInfo?.count ?: 1) >= 2 && onSwitchBranch != null) {
                BranchSwitcher(
                    branchIndex = branchInfo!!.index,
                    branchCount = branchInfo.count,
                    isMainScreen = false,
                    onSwitchBranch = { delta -> onSwitchBranch(msg.id, delta) },
                    vibrator = vibrator
                )
            }
        }

        Role.TOOL -> Unit
    }
}

data class ParsedMessage(
    val userTask: String, val screenLayout: String
)

/** tap(x=100, y=200) */
fun ToolCall.display(): String {
    val args = runCatching { JsonParser.parseString(arguments).asJsonObject }.getOrNull()
    val argText = args?.entrySet()?.joinToString(", ") { (k, v) ->
        "$k=" + if (v.isJsonPrimitive) v.asJsonPrimitive.asString else v.toString()
    } ?: arguments
    return "$name($argText)"
}
