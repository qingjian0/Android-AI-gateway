# Firefox Android ChatGPT bridge (PoC)

This add-on is an optional bridge for users who sign in to `chatgpt.com` in Firefox Android. It is deliberately separate from Codex OAuth and does not automate login.

## Flow

1. Start the one-time Firefox bridge from the Android app.
2. The app starts a temporary listener on `127.0.0.1:18765` and displays a 12-digit pairing code.
3. In Firefox, sign in to `https://chatgpt.com`, open this add-on, enter the code, and tap **Send ChatGPT session**.
4. The add-on reads only the ChatGPT session cookie (including numbered chunks) and POSTs it to the Android loopback listener.
5. The app imports it into the existing `chatgpt-web` account store.

## Permissions

- `cookies` plus the `chatgpt.com` host permission are needed to read the HttpOnly session cookie.
- The loopback host permission is used only for the explicit transfer to the Android app.
- No cookie is sent to a remote server by this add-on.

## Important limitations

- This is a proof of concept. It still needs Android UI/service wiring, an end-to-end Firefox Android install test, and a real session validation test.
- Cookie transfer does not solve ChatGPT Sentinel/Turnstile/Proof-of-Work checks. A raw API request may still receive HTTP 403.
- The extension must be packaged and signed for normal Firefox Android installation (for example, through AMO).
- Do not install untrusted copies of this extension. Never share the pairing code.
