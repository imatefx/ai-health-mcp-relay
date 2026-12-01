const esc = (s: string) =>
  s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);

export function loginPage(opts: { requestId: string; clientName: string; redirectUri: string; error?: string }): string {
  const target = new URL(opts.redirectUri);
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Authorize access to health data</title>
<style>
  :root { color-scheme: light dark; font-family: system-ui, sans-serif; }
  body { display: grid; place-items: center; min-height: 100vh; margin: 0; background: Canvas; }
  main { width: min(380px, 90vw); padding: 28px; border: 1px solid color-mix(in srgb, CanvasText 15%, transparent); border-radius: 12px; }
  h1 { font-size: 1.15rem; margin: 0 0 12px; }
  p { line-height: 1.45; margin: 0 0 12px; }
  .muted { opacity: .7; font-size: .9rem; }
  .err { color: #c62828; }
  .dest { padding: 10px 12px; border-radius: 8px; background: color-mix(in srgb, CanvasText 7%, transparent); word-break: break-all; }
  code { font-size: .95rem; }
  input, button { width: 100%; box-sizing: border-box; font: inherit; padding: 10px 12px; border-radius: 8px; }
  input { border: 1px solid color-mix(in srgb, CanvasText 30%, transparent); margin: 4px 0 14px; }
  .row { display: flex; gap: 8px; }
  button { border: 0; cursor: pointer; background: #2e7d32; color: white; }
  button.secondary { background: transparent; color: CanvasText; border: 1px solid color-mix(in srgb, CanvasText 30%, transparent); }
</style></head>
<body><main>
  <h1>Allow an app to read your health data?</h1>
  <p>An app calling itself <b>${esc(opts.clientName)}</b> wants to run read-only health queries on your phone through this relay.</p>
  <p class="dest">Access will be sent to<br><code>${esc(target.protocol)}//<b>${esc(target.host)}</b>${esc(target.pathname)}</code></p>
  <p class="muted">Only continue if you started this from that app just now. If you didn't, click Deny.</p>
  ${opts.error ? `<p class="err" role="alert">${esc(opts.error)}</p>` : ""}
  <form method="post" action="/oauth/login">
    <input type="hidden" name="request_id" value="${esc(opts.requestId)}">
    <label for="password">Relay password</label>
    <input id="password" name="password" type="password" autocomplete="current-password" required autofocus>
    <div class="row">
      <button class="secondary" type="submit" name="decision" value="deny" formnovalidate>Deny</button>
      <button type="submit" name="decision" value="allow">Allow</button>
    </div>
  </form>
</main></body></html>`;
}

export function messagePage(title: string, message: string): string {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)}</title><style>:root{color-scheme:light dark;font-family:system-ui,sans-serif}body{max-width:420px;margin:15vh auto;padding:0 20px}</style>
</head><body><h1>${esc(title)}</h1><p>${esc(message)}</p></body></html>`;
}
