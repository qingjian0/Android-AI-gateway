# ChatGPT Android App Session 实测记录

> 本文记录用户在 2026-12-01 前后提供的实测摘要。没有保存账号邮箱、用户 ID、access token、refresh token、Cookie、原始 JWT 或 Auth0 XML 内容。

## 凭证来源与范围

- 来源：ChatGPT Android App 的 Auth0 会话存储（用户当前环境中为 `com.auth0.authentication.storage.xml`）。
- 这是 ChatGPT App Session，不是本项目的 SIWC Dynamic Client 凭证。
- 该会话用于访问 `chatgpt.com/backend-api`；不得把它的 token、refresh token、client ID 或 scope 交给 SIWC 流程。

## 用户提供的实测结果

| 项目 | 实测 | 解释 |
|---|---|---|
| `plan_type` | `free` | 账号计划为 Free |
| JWT `scp` | `email, model.read, model.request, offline_access, openid, organization.read, organization.write, profile` | App Session 声明；不等同 SIWC token response 的 `scope` |
| `/backend-api/me` | HTTP 200 | 当前 App Session 可读取账号信息 |
| `/backend-api/models` | HTTP 200 | 当前 App Session 可读取模型目录 |
| 模型列表 | 包含 `gpt-5.6-terra-wm` | 仅证明模型目录返回该项，不保证每种调用方式均可用 |
| `/backend-api/conversation/limit` | HTTP 400 | 请求缺少 `conversation_id`；接口可用性尚未验证 |
| kit 中旧 refresh token | HTTP 401 `invalid_refresh_token` | 该值已失效，用户报告 App 刷新时会轮换 refresh token |
| 最新 access token | 用户报告有效至 2026-12-06 | 仅为当时观测到的过期时间，不应写入长期逻辑 |

## 结论边界

1. 已验证：当前 App Session 可以访问 `/backend-api/me` 和 `/backend-api/models`。
2. 未验证：conversation、Responses API、其他 Backend API 路径及模型推理能力。
3. 用户提供的 App Session `scp` 中没有 `chatgpt.tokens.use.direct`。这不是 SIWC token response scope 的替代品；SIWC 权限必须由独立 SIWC 授权事务判断。
4. Free 计划与 API scope 是不同维度。不得用 `plan_type` 推断权限，也不得把登录成功解释为 API 额度。

## Kit 凭证提取规则

- 每次提取都从 App 当前凭证存储读取最新值，不复用 kit 中缓存的旧 refresh token。
- App 成功刷新后，必须将新的 refresh token 与对应 access token 作为同一凭证版本原子更新；旧 refresh token 不得继续使用。
- 遇到 `401 invalid_refresh_token`，停止自动重试并要求重新从可信的当前 App 存储获取凭证/重新登录。
- access token 和 refresh token 必须分开记录有效期/状态；不能根据 access token 尚未过期推断 refresh token 有效。
- `com.auth0.authentication.storage.xml` 是当前环境观察到的文件名，不保证不同 App 版本、设备或 Auth0 SDK 版本始终使用相同路径/格式。提取器应先定位当前应用的真实存储，不应硬编码未经验证的绝对路径。
- 不把原始 XML、Cookie、JWT 或任何真实 token 提交到 Git、项目文档、Issue、日志、截图或测试样例。文档只保留脱敏后的结构和状态。

## 后续实施边界

当前仓库尚未实现 App Session 的安全导入/刷新/Backend API Provider。不能只凭上述观测猜测 Auth0 refresh endpoint、请求头、签名或其他未测试协议。先对用户提供的当前凭证结构做脱敏字段识别，再以可重复的请求证据确定接口合同；缺少证据的刷新实现保持禁用，而不是伪造成功状态。
