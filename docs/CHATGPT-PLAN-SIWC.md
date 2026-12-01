# ChatGPT Plan Usage（Sign in with ChatGPT）Android 集成规范

> 状态：已完成官方协议核对；**尚未实现为可用供应商**。本文是 `feat/chatgpt-plan-siwc` 分支上的实施契约，不能视为功能已上线或已构建验证。

## 1. 目标与边界

新增独立供应商 `chatgpt-plan`，让用户明确授权后使用符合条件的 ChatGPT 计划额度调用 OpenAI Responses API。

必须保留现有 `chatgpt`：
- `chatgpt`：当前 Codex 后端（`chatgpt.com/backend-api/codex`），现有 OAuth、凭证刷新、模型与 Responses 转换均不改。
- `chatgpt-plan`：OpenAI 官方 Sign in with ChatGPT 开源客户端动态注册流程，调用 `https://api.openai.com/v1/responses`。
- `chatgpt-web`：现有 Web 会话通道，不与上述两者合并。

这不是读取 ChatGPT 对话历史，也不是 OpenAI API Key。只有用户实际授予 `chatgpt.tokens.use.direct` 时，才能启用 Plan Usage 推理；身份登录成功本身不等于取得推理权限。



## 1.1 与 ChatGPT Android App 会话凭证严格隔离（实测后补充）

项目中存在两类完全不同的凭证，**不得合并、互换或共用刷新逻辑**：

| 凭证族 | 来源 / 授权方 | 目标资源 | 主要用途 |
|---|---|---|---|
| ChatGPT App Session | ChatGPT Android App 的 Auth0 会话存储 | `chatgpt.com/backend-api/*` | App 会话身份及已实测可访问的 Backend API |
| SIWC Dynamic Client | `auth.openai.com` 的 Sign in with ChatGPT 动态注册 | `https://api.openai.com/v1` | 官方 SIWC 授权的 Responses API / Plan Usage |

两类凭证必须分别保存 issuer、client ID、subject、resource/audience、scope、token 与刷新状态。禁止把 App Session 的 refresh token 交给 SIWC token endpoint，反之亦然；禁止把两类 token 放在同一个 provider/account namespace 中。

### Scope 判定规则

- SIWC Plan Usage 权限只根据**该 SIWC 授权事务对应的 token response 中实际授予的 `scope`** 判断；必须包含 `chatgpt.tokens.use.direct`。
- App Session JWT 中的 `scp` 是另一套会话声明。即使它没有 `chatgpt.tokens.use.direct`，也不能单独作为 SIWC 授权响应的证据；也不能因 App Session 的 Backend API 返回 200 就推断 SIWC Responses API 可用。
- App Session 的 `/backend-api/me`、`/backend-api/models` 成功，只证明对应 App Session 可访问这两个端点。不能推断 conversation、Responses API 或其他 Backend API 端点可用。
- `plan_type=free` 是账号计划信息，不是 API scope，也不构成 API 权限判断条件。

### Refresh token 规则

每个凭证族必须由自己的授权客户端刷新，并独立原子保存返回的 replacement refresh token。旧 token 一旦轮换成功即不得再使用。遇到 `401 invalid_refresh_token` 时停止盲目重试，标记该凭证需要重新授权/从可信的当前存储重新提取；不得用另一凭证族的 refresh token 兜底。

## 2. 官方 OAuth 合同（不可猜测或复用旧参数）

官方文档：
- https://developers.openai.com/siwc/token-sharing-open-source
- https://developers.openai.com/siwc/token-sharing-open-source/sign-in
- https://developers.openai.com/siwc/token-sharing-open-source/token-reference
- https://developers.openai.com/cookbook/articles/sign-in-with-chatgpt

### 首次注册

1. 为本安装生成并持久化稳定的 `ext_agent_host_id`。优先使用 RFC 9278 JWK thumbprint URI（由本机公钥派生）；UUIDv4 URI `urn:uuid:<uuid>` 也是官方支持的替代格式。不要用邮箱、账号 ID 或其他个人信息。
2. 每次授权生成全新的 `state`、OIDC `nonce`、PKCE verifier（S256）。
3. 先启动 loopback listener，再打开系统浏览器。回调 URI 使用：
   - scheme：`http`
   - host：`127.0.0.1`（不能替换成 `localhost`）
   - path：`/auth/callback`（不可改成 `/callback`）
   - port：固定或动态可用端口；每次授权中 authorize 和 token exchange 必须使用完全相同的 URI。
4. 授权地址：`https://auth.openai.com/api/accounts/authorize`。
5. 首次注册 query 参数：
   - `client_id=dynamic_agent_client`（只作为首次注册入口，不是最终 client ID）
   - `agent_name_hint`：应用真实名称，所有安装保持一致
   - `ext_agent_host_id`：上述持久 host ID
   - `response_type=code`
   - `redirect_uri=<本次精确 loopback URI>`
   - `scope=openid profile email offline_access resource.invoke chatgpt.tokens.use.direct`
   - `resource=https://api.openai.com/v1`
   - `state=<本次随机值>`
   - `nonce=<本次随机值>`
   - `code_challenge_method=S256`
   - `code_challenge=<BASE64URL(SHA256(verifier))，无 padding>`
6. 回调必须验证 state，并先检查 OAuth error。首次注册成功回调必须带服务端签发的 `client_id`（通常为 `oaiapp_...`）。缺少它视为注册未完成；**绝不能把 `dynamic_agent_client` 保存为账号 client ID**。

### 再次授权 / 多账号

- 每个 ChatGPT 账号/工作区的动态注册 client ID 单独保存；重新授权必须复用该签发 ID。
- 可在重授权时传递同一账号上次验证过的 `id_token_hint`，也可传 `login_hint`；两者必须属于同一账号。不要把一个账号的 hint 用到另一个账号。
- 回调若带 client ID，必须与 pending attempt 预期 ID 一致；不能静默覆盖已绑定的 client ID。
- 账号身份以验证后的 ID Token `sub` 为准；邮箱不是稳定主键。账号键至少应区分 `sub + issued client_id`，避免不同 workspace/client registration 合并。
- 首次授权与新增账号应先暂存，完成身份验证后再进入账号池；不能覆盖当前活跃账号。

## 3. Code exchange 与安全验证

Token endpoint：`https://auth.openai.com/api/accounts/oauth/token`。

使用 `application/x-www-form-urlencoded` POST：
- `grant_type=authorization_code`
- `client_id=<callback 返回的签发 ID，或本次重授权已保存的 ID>`
- `code=<callback code>`
- `code_verifier=<本次 PKCE verifier>`
- `redirect_uri=<与授权请求完全相同的 URI>`
- `resource=https://api.openai.com/v1`

此开源动态注册公共客户端流程不需要 client secret 或 partner API key。

必须执行：
1. pending transaction 一次性消费、过期检查、state 精确匹配；处理 `access_denied` 等错误时不交换 code。
2. 从 OpenAI JWKS 验证 ID Token 签名；校验 issuer（`https://auth.openai.com`）、audience（本次签发 client ID）、exp、nonce。
3. 对已有账号重新授权，验证后的 subject 必须与所选账号匹配；不匹配则拒绝更新。
4. 检查 token response 的 granted `scope`，只有包含 `chatgpt.tokens.use.direct` 才允许 Plan Usage。身份 scopes 与推理 scopes 分开判断。
5. `resource.invoke` 也应记录并按官方返回 scopes 校验。
6. 不把 access token、refresh token、ID token、authorization code、PKCE verifier 写入日志、异常、UI 或 Git。

Token response 应保存 `access_token`、`refresh_token`、`id_token`、`token_type`、`expires_in`、实际 granted `scope`、`earliest_refresh_at`（若返回）、签发 client ID、验证后的 subject/email、host ID 和保存时间。

## 4. Refresh 与凭证存储

- Access token 文档标示有效期约 1 小时；refresh token 约 30 天，成功刷新会返回替换后的 refresh token。
- Refresh 使用 `application/x-www-form-urlencoded` POST 到 `https://auth.openai.com/api/accounts/oauth/token`，字段为 `grant_type=refresh_token`、已签发的 `client_id`、当前 `refresh_token`、`resource=https://api.openai.com/v1`；省略 scope 以保留原授权。刷新成功后将 access token、expires、granted scopes、替换后的 refresh token 作为一个原子凭证版本保存。
- 若响应返回新 refresh token，必须立即替换旧值；绝不能只更新 access token。
- 刷新失败、撤销或 scope 不再包含 direct-use 时，应将账号标为需要重新授权/不可用于推理，不得无限重试或静默回退到旧 refresh token。
- Android 端必须复用现有 Keystore 加密存储；host ID 属于安装标识，可单独持久化，不是认证凭证。
- 退出时从 `https://auth.openai.com/.well-known/openid-configuration` 读取 `revocation_endpoint`，以 form POST 发送 `token=<refresh_token>`、`token_type_hint=refresh_token`、签发的 `client_id`。确认撤销后清理本地 token；网络失败/5xx 时保留必要信息并退避重试，若用户选择仅本地退出，应明确说明远端撤销未确认。撤销 session 不会删除 client registration。

## 5. Responses API 供应商边界

- 模型目录必须从 `GET https://api.openai.com/v1/models` 读取，使用当前 profile 的 Bearer token；仅展示 `visibility == list` 的模型，并以 `slug` 作为模型 ID、`display_name` 作为名称。切换账号后重新拉取。
- 仅调用 `POST https://api.openai.com/v1/responses`，Bearer 使用当前有效 access token；每次请求强制 `store:false`、`stream:true`，`input` 必须是包含本轮所需上下文的数组。成功必须收到 `response.completed`，不能把连接结束或 `response.incomplete` 当作成功。
- Preview 明确不支持 `background`、`conversation`、`max_output_tokens`、`max_tool_calls`、`metadata`、`moderation`、`multi_agent`、`prompt`、`prompt_cache_retention`、`safety_identifier`、`temperature`、`top_logprobs`、`top_p`、`truncation`、`user`、`previous_response_id`（HTTP）；`system` role message 也不接受，应使用 `instructions` 或 developer message。Image generation、File Search、Code Interpreter、native computer use、hosted MCP/connectors、tool_search、audio/video、Files upload 和 transcription API 不在当前 Plan Usage preview 支持范围内。
- 不能直接复用 Codex 私有端点协议。请求映射必须剔除不支持字段，流处理必须识别 `response.output_text.delta`、`response.failed`、`response.incomplete`、`response.completed`，并保留结构化错误码。
- `:core` Provider 对外仍保持 OpenAI request in / OpenAI response out；Responses SSE 转换封装在 `chatgpt-plan` Provider 内。
- 若官方没有承诺某个模型或参数可用，模型目录不得凭空宣称支持。请求失败应保留上游错误类别，不能把权限不足当成普通模型错误换号。
- 未取得 `chatgpt.tokens.use.direct` 时可以展示已验证的身份信息，但不应把该账号暴露为可推理账号。

## 6. Android 集成方案

现有 `LoopbackCallbackServer` 已支持传入 port=0 后读取实际监听端口，但当前实现需要在新增 provider 里固定使用官方要求的 `/auth/callback`，并将精确 URI带入 token exchange。不要改坏现有 Codex 1455、Antigravity 51121 等回调。

推荐新增：
- `core/provider/chatgptplan/`：独立常量、pending transaction、PKCE、动态 client 注册、token exchange、JWKS/ID Token 验证、credential、refresh、Responses API provider。
- `ProviderBootstrap`：只增加新 provider 登记；不覆盖现有 `ChatGPTProvider`。
- Android UI：独立的「ChatGPT Plan」登录/授权状态、scope 权限状态、账号选择/新增/重新授权/删除。
- host ID 在应用安装生命周期内稳定；账号的 issued client ID 与验证身份绑定保存。
- 登录打开系统 Custom Tabs。当前 loopback 是 HTTP 127.0.0.1，因此不要改用 Chrome Auth Tab（Auth Tab 不支持 HTTP loopback）；除非未来改成已验证的 HTTPS App Link 并完成 Digital Asset Links。

## 7. 验收清单（全部通过才可称完成）

- [ ] 首次动态注册拿到并持久化真实 issued client ID。
- [ ] 回调 state、OAuth error、一次性消费、超时、错误 client ID 测试通过。
- [ ] PKCE verifier 与同一精确 redirect URI 成功完成 token exchange。
- [ ] JWKS 签名、issuer、audience、exp、nonce 验证均有正反测试。
- [ ] 未授权 direct-use scope 时，推理被阻止；授权后可调用 Responses API。
- [ ] refresh token 轮换原子持久化；旧 refresh token 不会覆盖新值。
- [ ] 重启后可恢复 host ID、client ID、账号与刷新流程。
- [ ] 多账号/多 workspace 不串号；重新授权不能替换错误 subject。
- [ ] SSE 转换、非 2xx 错误、取消/断流、限流与过期处理测试通过。
- [ ] 现有 Codex `chatgpt`、`chatgpt-web`、其他 Provider 回归测试通过。
- [ ] `:core:test`、Android 单元测试、release 构建通过；真机 Custom Tabs + loopback 完成端到端验证。

## 8. 当前仓库实况与未完成项

本次核对到的现状：
- `ChatGPTProvider` 当前是 Codex 后端实现，固定 client ID/redirect URI；不能把它的 OAuth client 或 endpoint 直接拿来实现 Plan Usage。
- `LoopbackCallbackServer` 已支持动态监听端口，但 provider 必须自己固定 path 并保留精确 redirect URI。
- `ProviderAccount.secret` 是 provider 私有 JSON，账号池无需改 schema；Android 主存储已有 Keystore 加密路径。
- `ProviderBootstrap` 是 core Provider 登记点。

本分支已新增独立的 `ChatGPTPlanAuthClient` 协议层、`ChatGPTPlanIdentityVerifier`（RS256/JWKS、iss/aud/exp/iat/nbf/nonce）和基础 OAuth 单元测试。尚未新增可注册的 Kotlin Provider、UI、账号加密存储接线、Responses API 适配，也尚未运行构建或真机测试。原因是本轮 GitHub 工具只提供远端文件读取/提交，没有本地工作区或构建执行环境；在未完整读取 UI 注册/账号流程和协议实现文件前直接拼接代码会有破坏现有登录链的风险。后续实现必须逐项完成上面的验收清单，不能把本规范当成功能交付。
