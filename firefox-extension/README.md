# Firefox Android ChatGPT bridge (PoC)

This add-on is an optional bridge for users who sign in to `chatgpt.com` in Firefox Android. It is deliberately separate from Codex OAuth and does not automate login.

## Flow

1. Open the GPT provider page in Android AI Gateway and tap **启动 Firefox 会话桥接**.
2. The app starts a temporary listener on `127.0.0.1:18765` and displays a 12-digit pairing code.
3. In Firefox Android, sign in to `https://chatgpt.com`, open this add-on, enter the code, and tap **Send ChatGPT session**.
4. The add-on reads ChatGPT first-party cookies (including the session-token chunks) and POSTs them only to the Android loopback listener.
5. The app imports it into the existing `chatgpt-web` account store. The pairing code is single-use and the listener expires after five minutes.

## Permissions

- `cookies` plus the `chatgpt.com` host permission are needed to read the HttpOnly session cookie.
- The loopback host permission is used only for the explicit transfer to the Android app.
- No cookie is sent to a remote server by this add-on. The full first-party cookie header is transferred to the local app because the existing GPT Web provider expects the browser's cookie set.

## Important limitations

- This is a proof of concept. The Android UI and receiver are wired, but an end-to-end Firefox Android install test and real session validation are still outstanding.
- Cookie transfer does not solve ChatGPT Sentinel/Turnstile/Proof-of-Work checks. A raw API request may still receive HTTP 403.
- The extension must be packaged and signed for normal Firefox Android installation (for example, through AMO).
- Do not install untrusted copies of this extension. Never share the pairing code.
