package dev.aigw.app.ui.providers.chatgptweb

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus

object ChatGPTWebUi : ProviderUi {
    override val id = "chatgpt-web"
    override fun description() = "ChatGPT 网页普通对话（非 Codex）"

    @Composable
    override fun Icon(modifier: Modifier) {
        Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = modifier)
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        var cookie by remember { mutableStateOf("") }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionCard {
                SectionLabel("导入 ChatGPT 网页会话")
                Text(
                    "在你自己的 ChatGPT 网页登录会话中获取 Cookie；粘贴完整 Cookie 请求头，或只粘贴 __Secure-next-auth.session-token 的值。凭证会保存在本机加密存储中。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = cookie,
                    onValueChange = { cookie = it },
                    label = { Text("Cookie / session token") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )
                Button(
                    onClick = { actions.onImport(id, cookie.trim()); cookie = "" },
                    enabled = cookie.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("导入会话") }
            }
        }
    }
}
