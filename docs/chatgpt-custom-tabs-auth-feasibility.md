# ChatGPT Custom Tabs 登录态交接可行性

## 结论

当前 Android 端可以用 AndroidX Browser Custom Tabs 打开 ChatGPT 登录页，并复用默认浏览器已有的登录 Cookie；但**仅靠 Custom Tabs，应用无法读取 ChatGPT 的 Cookie 或 `/api/auth/session` 响应中的 `accessToken`**。

因此，不能把“浏览器里已经登录”误报成“应用已拿到 Token”。

## 已核对的项目现状

- `:app` 已依赖 `androidx.browser:browser:1.10.0`。
- Codex 已有独立的 OAuth + PKCE + localhost loopback callback 流程。
- `chatgpt-web` 当前依赖 Cookie 调用 `/api/auth/session` 换取网页 `accessToken`。
- 当前 ChatGPT Web 登录 UI 使用 WebView 与 WebView 专属的 `CookieManager`；这不是 Chrome Custom Tabs 的 Cookie 存储。

## Custom Tabs 能做什么

1. 启动系统浏览器中的 ChatGPT 登录页。
2. 复用浏览器已有的 ChatGPT 登录状态。
3. 使用 Custom Tabs postMessage 建立经过浏览器来源校验的消息通道，但网页必须主动实现相应的消息处理逻辑。
4. 在身份提供方主动重定向到应用回调 URI 时，使用 Auth Tab / App Link / 自定义 scheme 接收回调。

## 不能假设的能力

- Custom Tabs 不向宿主 App 暴露浏览器 Cookie 数据库。
- Custom Tabs postMessage 不是任意网页 JavaScript 执行接口；ChatGPT 页面必须主动配合发送 Token。
- `callback_path` 是 ChatGPT 页面自身的路径参数，不能据此假定 ChatGPT 会把网页 Session 或 Token 重定向到应用自定义 URI。
- 把 `/api/auth/session` 作为浏览器地址打开，只会让浏览器显示响应，不会把响应体交给 Android App。
- WebView 的 `CookieManager` 与 Chrome Custom Tabs 的浏览器 Cookie 存储不是可供应用随意互读的共享接口。

## 可行路径

### A. ChatGPT 官方提供 App OAuth / 回调

若 ChatGPT 提供面向该网页 Session 的公开 OAuth 客户端流程，并支持应用回调，则使用 Custom Tabs / Auth Tab + PKCE + state + loopback 或 App Link。现有 Codex OAuth 不能冒充 ChatGPT Web Session OAuth。

### B. ChatGPT 网页主动支持可信 postMessage

只有在 ChatGPT 页面主动实现并承诺稳定支持向指定应用来源发送最小化 Session 结果时，才能使用 Custom Tabs postMessage 接收。当前没有发现可依赖的 ChatGPT Web 页面协议。

### C. 继续使用应用可控的浏览器容器

若必须自动读取网页 `/api/auth/session`，需要由应用控制页面执行环境（例如 WebView 同源读取）。这与“只使用 Custom Tabs”是不同架构，不能把两者的 Cookie 能力混为一谈。

## 安全要求

- 不记录、不显示、不写入日志明文 Cookie 或 Token。
- 回调必须校验 scheme/host/path、随机 state 和一次性有效期。
- Token 必须进入现有加密账号存储。
- 只有实际成功解析并验证 `accessToken` 后，UI 才能显示“已登录 / 已获取凭证”。
- 不绕过 Sentinel、Turnstile 或其他账号安全验证。

## 本次实现决策

在没有可用的 ChatGPT Web 回调协议前，不把 Custom Tabs 登录按钮伪装成自动 Token 导入功能，也不移除当前可工作的 WebView 路径。先保留 Codex OAuth 的 Custom Tabs/loopback 实现，并将 ChatGPT Web Custom Tabs 自动取 Token 标记为上游协议阻塞项。
