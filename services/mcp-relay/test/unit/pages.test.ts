import { describe, expect, it } from "vitest";
import { loginPage, messagePage } from "../../src/auth/pages.js";

const XSS = `<img src=x onerror="alert('x')">&`;
const XSS_ESCAPED = "&lt;img src=x onerror=&quot;alert(&#39;x&#39;)&quot;&gt;&amp;";

describe("loginPage", () => {
  it("escapes the client name, request id and error message", () => {
    const html = loginPage({ requestId: `"><script>`, clientName: XSS, redirectUri: "http://localhost/cb", error: XSS });
    expect(html).not.toContain("<img");
    expect(html).not.toContain("<script>");
    expect(html).toContain(`<b>${XSS_ESCAPED}</b>`);
    expect(html).toContain(`role="alert">${XSS_ESCAPED}</p>`);
    expect(html).toContain('name="request_id" value="&quot;&gt;&lt;script&gt;"');
  });

  it("shows the redirect target's scheme, host and path but not its query", () => {
    const html = loginPage({ requestId: "r", clientName: "Claude", redirectUri: "https://claude.ai:8443/api/cb?secret=1#frag" });
    expect(html).toContain("<code>https://<b>claude.ai:8443</b>/api/cb</code>");
    expect(html).not.toContain("secret=1");
    expect(html).not.toContain("frag");
  });

  it("escapes the redirect path for custom schemes", () => {
    const html = loginPage({ requestId: "r", clientName: "C", redirectUri: `cursor://host/a'b"c` });
    expect(html).toContain("cursor://<b>host</b>/a&#39;b%22c");
  });

  it("renders no error block without an error", () => {
    expect(loginPage({ requestId: "r", clientName: "C", redirectUri: "http://localhost/" })).not.toContain('role="alert"');
  });

  it("posts the form to /oauth/login with allow and deny decisions", () => {
    const html = loginPage({ requestId: "r", clientName: "C", redirectUri: "http://localhost/" });
    expect(html).toContain('<form method="post" action="/oauth/login">');
    expect(html).toContain('name="decision" value="deny" formnovalidate');
    expect(html).toContain('name="decision" value="allow"');
  });

  it("throws on an unparseable redirect URI rather than rendering it raw", () => {
    expect(() => loginPage({ requestId: "r", clientName: "C", redirectUri: "<not a url>" })).toThrow(TypeError);
  });
});

describe("messagePage", () => {
  it("escapes title and message", () => {
    const html = messagePage(XSS, XSS);
    expect(html).not.toContain("<img");
    expect(html).toContain(`<title>${XSS_ESCAPED}</title>`);
    expect(html).toContain(`<h1>${XSS_ESCAPED}</h1><p>${XSS_ESCAPED}</p>`);
  });
});
