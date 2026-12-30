local http = require("trunkline.http")

test("parseUrl accepts bare domains and ports", function()
  local u = http.parseUrl("Acme.Craft")
  eq(u.host, "acme.craft"); eq(u.port, 80); eq(u.path, "/")
  u = http.parseUrl("http://10.0.1.5:8080/a/b?x=1#frag")
  eq(u.host, "10.0.1.5"); eq(u.port, 8080); eq(u.path, "/a/b"); eq(u.query, "x=1"); eq(u.fragment, "frag")
  eq(http.formatUrl(u), "http://10.0.1.5:8080/a/b?x=1#frag")
end)

test("parseUrl refuses other schemes, userinfo, control characters and bad ports", function()
  for _, bad in ipairs({ "gopher://a.craft", "ftp://a.craft", "http://user@a.craft/", "http://a.craft:0/",
    "http://a.craft:70000", "http://a.craft/\r\nHost: x", "", "http://" }) do
    local u, code = http.parseUrl(bad)
    eq(u, nil, bad); eq(code, "invalid", bad)
  end
end)

test("https addresses keep their scheme and default port", function()
  local u = http.parseUrl("https://Acme.Craft/a")
  eq(u.scheme, "https"); eq(u.port, 443)
  eq(http.formatUrl(u), "https://acme.craft/a")
  eq(http.formatUrl(http.parseUrl("https://a.craft:80/")), "https://a.craft:80/")
  eq(http.resolveUrl("https://a.craft/x/y", "z"), "https://a.craft/x/z")
  eq(http.resolveUrl("https://a.craft/", "//b.craft/p"), "https://b.craft/p")
  eq(http.resolveUrl("https://a.craft/", "http://b.craft/"), "http://b.craft/")
end)

test("resolveUrl follows relative references", function()
  local base = "http://acme.craft/docs/page.html?q=1"
  eq(http.resolveUrl(base, "other.html"), "http://acme.craft/docs/other.html")
  eq(http.resolveUrl(base, "/top"), "http://acme.craft/top")
  eq(http.resolveUrl(base, "../up"), "http://acme.craft/up")
  eq(http.resolveUrl(base, "../../../.."), "http://acme.craft/")
  eq(http.resolveUrl(base, "?z=2"), "http://acme.craft/docs/page.html?z=2")
  eq(http.resolveUrl(base, "#s"), "http://acme.craft/docs/page.html?q=1#s")
  eq(http.resolveUrl(base, "//b.craft/x"), "http://b.craft/x")
  eq(http.resolveUrl(base, "http://c.craft"), "http://c.craft/")
  eq(http.resolveUrl(base, "javascript:alert(1)"), nil)
end)

test("form encoding round-trips every byte", function()
  local all = {}
  for i = 0, 255 do all[#all + 1] = string.char(i) end
  all = table.concat(all)
  local encoded = http.buildQuery({ { "k y", all }, { "b", "a+b&c=d" } })
  truthy(not encoded:find("[\0-\32]"), "raw bytes left in query")
  local map = http.parseQuery(encoded)
  eq(map["k y"], all); eq(map.b, "a+b&c=d")
end)

test("cookies are scoped to the exact host and path", function()
  local jar = http.cookieJar()
  jar:store("acme.craft", { "sid=abc; Path=/app", "seen=1; Max-Age=60" })
  eq(jar:header("acme.craft", "/app/x"), "sid=abc; seen=1")
  eq(jar:header("acme.craft", "/apple"), "seen=1")
  eq(jar:header("www.acme.craft", "/app"), nil)
  jar:store("acme.craft", { "seen=; Max-Age=0" })
  eq(jar:header("acme.craft", "/"), nil)
end)
