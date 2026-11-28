package dev.aigw.app.ui.providers.chatgpt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.AccountCardShell
import dev.aigw.app.ui.ChoiceChip
import dev.aigw.app.ui.OutlineActionButton
import dev.aigw.app.ui.PagedAccountList
import dev.aigw.app.ui.QuotaPackBar
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus

/** GPT 与 Codex 共用一个供应商入口，交互形式沿用 Trae 的区域选择器。 */
object ChatGPTUi : ProviderUi {
    override val id = "chatgpt"
    override val managesOwnAccounts: Boolean get() = true
    override fun description() = "GPT 网页对话 / Codex 订阅通道"

    @Composable
    override fun Icon(modifier: Modifier) {
        Icon(Icons.Filled.AutoAwesome, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary, modifier = modifier)
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        var gptMode by rememberSaveable {
            mutableStateOf(actions.providerOptionOf(id, "mode", "codex") == "gpt")
        }
        var cookie by remember { mutableStateOf("") }
        val activeProvider = if (gptMode) GPT_PROVIDER_ID else CODEX_PROVIDER_ID
        val scopedAccounts = remember(accounts, gptMode) {
            accounts.filter { it.providerId == activeProvider }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionCard(enterIndex = 0) {
                SectionLabel("服务类型")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("GPT", selected = gptMode) {
                        gptMode = true
                        actions.onUpdateProviderOption(id, "mode", "gpt")
                    }
                    ChoiceChip("Codex", selected = !gptMode) {
                        gptMode = false
                        actions.onUpdateProviderOption(id, "mode", "codex")
                    }
                }

                if (gptMode) {
                    SectionLabel("登录 · GPT（ChatGPT 网页版）")
                    Text(
                        "使用你自己的 ChatGPT 网页登录会话。粘贴完整 Cookie 请求头，或只粘贴 __Secure-next-auth.session-token 的值。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(value = cookie, onValueChange = { cookie = it },
                        label = { Text("Cookie / session token") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(onClick = {
                        actions.onImport(GPT_PROVIDER_ID, cookie.trim())
                        cookie = ""
                    }, enabled = cookie.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text("导入 GPT 网页会话")
                    }
                    Text(
                        "GPT 使用网页普通对话接口；与 Codex 分开保存。网页验证或接口变化可能导致请求失败。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SectionLabel("登录 · Codex")
                    Button(onClick = { actions.onWebLogin(CODEX_PROVIDER_ID, "") },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("在浏览器中登录 Codex 账号")
                    }
                    Text("保留原有 Codex OAuth 与 Responses 通道。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SectionCard(enterIndex = 1) {
                SectionLabel("${if (gptMode) "GPT" else "Codex"} 账号 · ${scopedAccounts.size} 个")
                if (scopedAccounts.isEmpty()) {
                    Text(if (gptMode) "还没有 GPT 网页会话，先导入 Cookie" else "还没有 Codex 账号，先登录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    PagedAccountList(scopedAccounts, keyOf = { it.uid }) { _, account ->
                        AccountCardShell(account = account, providerId = activeProvider, actions = actions,
                            extra = { if (!gptMode) CodexAccountExtra(account, actions) })
                    }
                    OutlineActionButton("刷新额度") { actions.onRefreshCredits(activeProvider, null) }
                }
            }
        }
    }

    @Composable
    private fun CodexAccountExtra(status: AccountStatus, actions: ProviderUiActions) {
        val packs = actions.creditPacksOf(CODEX_PROVIDER_ID, status.uid)
        LaunchedEffect(status.uid) {
            if (packs.isEmpty()) actions.onLoadCreditPacks(CODEX_PROVIDER_ID, status.uid)
        }
        if (packs.isEmpty()) return
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            packs.forEach { QuotaPackBar(it) }
        }
    }

    companion object {
        const val CODEX_PROVIDER_ID = "chatgpt"
        const val GPT_PROVIDER_ID = "chatgpt-web"
    }
}
