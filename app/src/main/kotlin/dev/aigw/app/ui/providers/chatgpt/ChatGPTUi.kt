package dev.aigw.app.ui.providers.chatgpt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.QuotaPackBar
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus

object ChatGPTUi : ProviderUi {

    override val id = "chatgpt"

    override fun description() = "ChatGPT 账号授权 · Codex API"

    @Composable
    override fun Icon(modifier: Modifier) {
        Icon(
            Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier,
        )
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        var showImport by rememberSaveable { mutableStateOf(false) }
        var credentials by rememberSaveable { mutableStateOf("") }
        val usableCount = accounts.count { it.usable }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard(enterIndex = 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SectionLabel("ChatGPT 账号")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = if (usableCount > 0) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "  $usableCount / ${accounts.size} 可用",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Button(
                    onClick = { actions.onWebLogin(id, "") },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                    Text("  使用 ChatGPT 账号授权")
                }

                Text(
                    text = "将通过 Custom Tabs 打开 ChatGPT 授权页。若浏览器已登录 ChatGPT，可继续使用现有登录状态；授权完成后自动回调并添加账号。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "采用 Codex OAuth + PKCE 安全授权，回调成功后自动保存 access token / refresh token，并在请求前自动续期。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "登录方式说明",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Text(
                    text = "这里使用 ChatGPT 官方 OAuth + PKCE 授权流程；Custom Tabs 复用浏览器登录态，但应用不会读取浏览器 Cookie。授权回调由本应用接收，凭证保存在本地账号池。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { showImport = !showImport },
                    modifier = Modifier.align(Alignment.Start),
                ) {
                    Text(if (showImport) "收起凭证导入" else "手动导入凭证 JSON")
                }
                if (showImport) {
                    OutlinedTextField(
                        value = credentials,
                        onValueChange = { credentials = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        maxLines = 8,
                        label = { Text("ChatGPT 凭证 JSON") },
                        supportingText = {
                            Text("支持 access_token / refresh_token，或 tokens 对象格式。请勿粘贴给他人。")
                        },
                    )
                    Button(
                        onClick = {
                            actions.onImport(id, credentials.trim())
                            credentials = ""
                            showImport = false
                        },
                        enabled = credentials.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("导入并添加账号")
                    }
                }
            }
        }
    }

    @Composable
    override fun AccountExtra(status: AccountStatus, actions: ProviderUiActions) {
        val packs = actions.creditPacksOf(id, status.uid)
        // 首次进详情页没有数据时拉一次（打上游；拉取结果回到 state.creditPacks）
        LaunchedEffect(id, status.uid) {
            if (packs.isEmpty()) {
                actions.onLoadCreditPacks(id, status.uid)
            }
        }
        if (packs.isEmpty()) return

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (pack in packs) {
                QuotaPackBar(pack)
            }
        }
    }
}
