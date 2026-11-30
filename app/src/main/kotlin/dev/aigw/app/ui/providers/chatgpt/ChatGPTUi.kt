package dev.aigw.app.ui.providers.chatgpt

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.selection.SelectionContainer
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
                    FirefoxBridgeLogin(onStart = actions.onStartFirefoxBridge)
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
    private fun FirefoxBridgeLogin(onStart: (onReady: (String) -> Unit) -> Unit) {
        var pairingCode by rememberSaveable { mutableStateOf("") }
        var status by rememberSaveable { mutableStateOf("") }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionLabel("Firefox 浏览器登录（可选）")
            Text(
                "如果你已在 Firefox Android 登录 ChatGPT，可用扩展把当前会话传给本应用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = {
                    pairingCode = ""
                    status = "正在启动本地桥接…"
                    onStart { code ->
                        pairingCode = code
                        status = "桥接已启动。请在 Firefox 扩展中输入配对码并发送会话。"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("启动 Firefox 会话桥接")
            }
            if (pairingCode.isNotEmpty()) {
                SelectionContainer {
                    Text(
                        "一次性配对码：$" + "{pairingCode}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            if (status.isNotEmpty()) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    @Composable
    private fun ChatGPTWebLogin(onSaveSession: (String) -> Unit) {
        val context = LocalContext.current
        var webView by remember { mutableStateOf<WebView?>(null) }
        var cookie by remember { mutableStateOf("") }
        var importedCookie by rememberSaveable { mutableStateOf("") }
        var showingLogin by rememberSaveable { mutableStateOf(false) }
        var loginStatus by remember { mutableStateOf("") }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { showingLogin = !showingLogin },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showingLogin) "收起登录页面" else "登录 ChatGPT")
            }

            if (showingLogin) {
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
                                ): Boolean = request.url.scheme != "https" || request.url.host?.let { host ->
                                    host == "chatgpt.com" || host.endsWith(".chatgpt.com") ||
                                        host == "openai.com" || host.endsWith(".openai.com") ||
                                        host == "google.com" || host.endsWith(".google.com") ||
                                        host == "gstatic.com" || host.endsWith(".gstatic.com") ||
                                        host == "apple.com" || host.endsWith(".apple.com") ||
                                        host == "microsoftonline.com" || host.endsWith(".microsoftonline.com")
                                } != true

                                override fun onPageFinished(view: WebView, url: String) {
                                    super.onPageFinished(view, url)
                                    if (url.startsWith(CHATGPT_ORIGIN)) {
                                        CookieManager.getInstance().flush()
                                        cookie = CookieManager.getInstance()
                                            .getCookie(CHATGPT_ORIGIN).orEmpty()
                                        if (hasSessionCookie(cookie)) {
                                            if (cookie != importedCookie) {
                                                importedCookie = cookie
                                                onSaveSession(cookie)
                                                loginStatus = "已获取登录会话，正在导入账号…"
                                            } else {
                                                loginStatus = "登录会话已获取"
                                            }
                                        } else {
                                            loginStatus = "请在页面中完成 ChatGPT 登录"
                                        }
                                    } else {
                                        loginStatus = "正在打开登录页面…"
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

                Text(
                    loginStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlineActionButton("重新检查登录状态") {
                    CookieManager.getInstance().flush()
                    cookie = CookieManager.getInstance().getCookie(CHATGPT_ORIGIN).orEmpty()
                    if (hasSessionCookie(cookie) && cookie != importedCookie) {
                        importedCookie = cookie
                        onSaveSession(cookie)
                        loginStatus = "已获取登录会话，正在导入账号…"
                    } else {
                        loginStatus = if (hasSessionCookie(cookie)) {
                            "登录会话已获取"
                        } else {
                            "尚未检测到登录会话，请先完成登录"
                        }
                    }
                }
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
