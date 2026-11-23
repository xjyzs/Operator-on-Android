package com.xjyzs.operator.utils.ui

import android.os.Vibrator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DrawerState
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.xjyzs.operator.utils.data.BranchInfo
import com.xjyzs.operator.utils.data.ChatMessage
import com.xjyzs.operator.utils.data.Role

@Composable
fun MainScreenMessageItem(
    msg: ChatMessage,
    toolResults: Map<String, String>,
    branchInfo: BranchInfo? = null,
    onSwitchBranch: ((Long, Int) -> Unit)? = null,
    onEditMessage: ((ChatMessage, String) -> Unit)? = null,
    vibrator: Vibrator? = null
) {
    when (msg.role) {
        Role.USER -> UserItem(
            text = msg.text,
            isMainScreen = true,
            branchIndex = branchInfo?.index ?: 1,
            branchCount = branchInfo?.count ?: 1,
            onSwitchBranch = onSwitchBranch?.let { fn -> { delta -> fn(msg.id, delta) } },
            onEdit = onEditMessage?.let { fn -> { taskText -> fn(msg, taskText) } },
            vibrator = vibrator
        )

        Role.ASSISTANT -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (msg.reasoningContent?.isNotBlank() ?: false) SelectionContainer {
                AssistantReasoningItem(msg.reasoningContent, true)
            }
            if (msg.text.isNotBlank()) SelectionContainer {
                Text(msg.text)
            }
            msg.toolCalls.forEach {
                SelectionContainer {
                    ToolCallItem(
                        it, toolResults[it.id], true
                    )
                }
            }
            if ((branchInfo?.count ?: 1) >= 2 && onSwitchBranch != null) {
                BranchSwitcher(
                    branchIndex = branchInfo!!.index,
                    branchCount = branchInfo.count,
                    isMainScreen = true,
                    onSwitchBranch = { delta -> onSwitchBranch(msg.id, delta) },
                    vibrator = vibrator
                )
            }
        }

        Role.TOOL -> Unit
    }
}

@Composable
fun LeftDrawer(
    usePermanentDrawer: Boolean,
    drawerState: DrawerState,
    gesturesEnabled: Boolean = true,
    drawerContent: @Composable (() -> Unit),
    content: @Composable (() -> Unit)
) {
    if (usePermanentDrawer) {
        PermanentNavigationDrawer({ drawerContent() }) {
            content()
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = gesturesEnabled,
            drawerContent = { drawerContent() }) { content() }
    }
}
