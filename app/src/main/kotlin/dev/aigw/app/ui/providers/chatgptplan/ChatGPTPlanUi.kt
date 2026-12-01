package dev.aigw.app.ui.providers.chatgptplan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.AccountCardShell
import dev.aigw.app.ui.PagedAccountList
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus

/** SIWC Plan Usage 独立入口，不复用 Codex 或 ChatGPT App Session 的账号。 */
object ChatGPTPlanUi : ProviderUi {
    override val id = "chatgpt-plan"

    override fun description() = "Sign in with ChatGPT · 官方 Plan Usage API"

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
        val scopedAccounts = accounts.filter { it.providerId == id }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionCard(enterIndex = 0) {
                SectionLabel("Sign in with ChatGPT")
                Text(
                    "使用独立的 SIWC OAuth 授权。登录会在系统浏览器 Custom Tab 中完成，并通过本机 127.0.0.1 回调；不会读取 ChatGPT App、Codex 或 WebView Cookie。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = { actions.onWebLogin(id, "") },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("添加 ChatGPT 账号")
                }
                Text(
                    "只有 SIWC token response 同时授予 resource.invoke 与 chatgpt.tokens.use.direct，才会启用 Plan Usage。账号计划档位和 App Session JWT 的 scp 不代表这项授权。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "已有账号可在展开账号卡片后单独重新授权；该流程复用原 client ID 和已验证身份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard(enterIndex = 1) {
                SectionLabel("Plan Usage 账号 · ${scopedAccounts.size} 个")
                if (scopedAccounts.isEmpty()) {
                    Text(
                        "尚未添加 SIWC 账号。它与现有 Codex、ChatGPT 网页会话账号完全分开。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    PagedAccountList(scopedAccounts, keyOf = { it.uid }) { _, account ->
                        AccountCardShell(
                            account = account,
                            providerId = id,
                            actions = actions,
                            extra = {
                                Button(
                                    onClick = { actions.onWebLoginForAccount(id, account.uid) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("重新授权此账号")
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
