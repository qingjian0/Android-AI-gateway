package dev.aigw.app.ui.providers.chatgpt

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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

/** GPT 网页会话与 Codex 共用入口，但使用完全独立的账号与 provider 路由。 */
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
                    SectionLabel("ChatGPT 网页登录")
                    Text(
                        "在下方页面直接登录你的 ChatGPT 账号。登录过程留在本应用的独立 WebView 中，不读取 Chrome 或其他应用的数据。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChatGPTWebLogin(
                        onSaveSession = { cookie -> actions.onImport(GPT_PROVIDER_ID, cookie) },
                    )
                    Text(
                        "保存后由网关验证网页会话，再用于 ChatGPT 网页普通对话。网页内部接口可能变化；遇到官方安全验证时会如实报错，不绕过验证。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SectionLabel("登录 · Codex")
                    Button(onClick = { actions.onWebLogin(CODEX_PROVIDER_ID, "") },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("在浏览器中登录 Codex 账号")
                    }
                    Text("Codex OAuth 与 Responses 通道保持独立，不会被当作 GPT 网页会话。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SectionCard(enterIndex = 1) {
                SectionLabel("${if (gptMode) "GPT 网页" else "Codex"} 账号 · ${scopedAccounts.size} 个")
                if (scopedAccounts.isEmpty()) {
                    Text(if (gptMode) "尚未保存 GPT 网页会话，请先在上方登录并保存" else "还没有 Codex 账号，请先登录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    PagedAccountList(scopedAccounts, keyOf = { it.uid }) { _, account ->
                        AccountCardShell(account = account, providerId = activeProvider, actions = actions,
                            extra = { if (!gptMode) CodexAccountExtra(account, actions) })
                    }
                    if (!gptMode) OutlineActionButton("刷新额度") {
                        actions.onRefreshCredits(activeProvider, null)
                    }
                }
            }
        }
    }

    @Composable
    private fun ChatGPTWebLogin(onSaveSession: (String) -> Unit) {
        val context = LocalContext.current
        var webView by remember { mutableStateOf<WebView?>(null) }
        var cookie by remember { mutableStateOf("") }
        var loginStatus by remember { mutableStateOf("正在准备 ChatGPT 登录页面…") }

        AndroidView(
            modifier = Modifier.fillMaxWidth().height(520.dp),
            factory = {
                CookieManager.getInstance().setAcceptCookie(true)
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean = request.url.scheme != "https"

                        override fun onPageFinished(view: WebView, url: String) {
                            super.onPageFinished(view, url)
                            if (url.startsWith(CHATGPT_ORIGIN)) {
                                cookie = CookieManager.getInstance()
                                    .getCookie(CHATGPT_ORIGIN).orEmpty()
                                loginStatus = if (hasSessionCookie(cookie)) {
                                    "检测到 ChatGPT 网页会话，可以保存"
                                } else {
                                    "页面已打开；请完成登录后再保存会话"
                                }
                            } else {
                                loginStatus = "正在进行安全登录跳转…"
                            }
                        }
                    }
                    webView = this
                    loadUrl(LOGIN_URL)
                }
            },
            update = { webView = it },
            onRelease = {
                if (webView === it) webView = null
                it.stopLoading()
                it.destroy()
            },
        )

        Text(loginStatus, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                webView?.reload()
                cookie = CookieManager.getInstance().getCookie(CHATGPT_ORIGIN).orEmpty()
                loginStatus = if (hasSessionCookie(cookie)) {
                    "检测到 ChatGPT 网页会话，可以保存"
                } else {
                    "正在重新检查登录状态…"
                }
            }, modifier = Modifier.weight(1f)) {
                Text("重新检查")
            }
            Button(
                onClick = { onSaveSession(cookie) },
                enabled = hasSessionCookie(cookie),
                modifier = Modifier.weight(1f),
            ) {
                Text("保存登录会话")
            }
        }
    }

    private fun hasSessionCookie(cookie: String): Boolean =
        cookie.split(';').any { item ->
            val name = item.trim().substringBefore('=')
            name == SESSION_COOKIE || name.startsWith("$SESSION_COOKIE.")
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

    private const val CHATGPT_ORIGIN = "https://chatgpt.com"
    private const val LOGIN_URL = "https://chatgpt.com/auth/login_with?callback_path="
    private const val SESSION_COOKIE = "__Secure-next-auth.session-token"

    const val CODEX_PROVIDER_ID = "chatgpt"
    const val GPT_PROVIDER_ID = "chatgpt-web"
}
