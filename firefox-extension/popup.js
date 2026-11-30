const SESSION_COOKIE = "__Secure-next-auth.session-token";
const BRIDGE_URL = "http://127.0.0.1:18765/v1/chatgpt-cookie";

const statusNode = document.getElementById("status");
const button = document.getElementById("send");
const codeInput = document.getElementById("code");

button.addEventListener("click", async () => {
  const code = codeInput.value.trim();
  if (!/^\d{12}$/.test(code)) {
    statusNode.textContent = "Enter the 12-digit code from Android.";
    return;
  }

  button.disabled = true;
  statusNode.textContent = "Reading the ChatGPT session…";
  try {
    const cookies = await browser.cookies.getAll({ url: "https://chatgpt.com/" });
    const sessionCookies = cookies
      .filter(cookie => cookie.name === SESSION_COOKIE || cookie.name.startsWith(SESSION_COOKIE + "."))
      .sort((a, b) => {
        const chunk = name => {
          const suffix = name.slice(SESSION_COOKIE.length + 1);
          return /^\d+$/.test(suffix) ? Number(suffix) : -1;
        };
        return chunk(a.name) - chunk(b.name);
      });

    if (sessionCookies.length === 0) {
      throw new Error("No ChatGPT session found. Sign in to chatgpt.com in Firefox first.");
    }

    // Keep all first-party cookies, as the existing WebView importer does; place
    // numbered session-token chunks first and preserve their numeric order.
    const sessionNames = new Set(sessionCookies.map(item => item.name));
    const orderedCookies = sessionCookies.concat(
      cookies.filter(item => !sessionNames.has(item.name))
    );
    const cookie = orderedCookies.map(item => item.name + "=" + item.value).join("; ");
    statusNode.textContent = "Sending session to the Android app…";
    const response = await fetch(BRIDGE_URL, {
      method: "POST",
      headers: {
        "Authorization": "Bearer " + code,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ cookie }),
      cache: "no-store",
      credentials: "omit"
    });

    if (!response.ok) {
      const message = await response.text();
      throw new Error(message || ("Android bridge returned HTTP " + response.status));
    }
    statusNode.textContent = "Session imported. You can close this popup.";
    codeInput.value = "";
  } catch (error) {
    statusNode.textContent = error instanceof Error ? error.message : "Transfer failed.";
  } finally {
    button.disabled = false;
  }
});
