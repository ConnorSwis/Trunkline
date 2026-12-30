-- The search index: robots rules, one file for each site, limits, and the move from the single old file.
local index = require("searching.index")
local searchd = require("searching.searchd")
local store = require("trunkline.store")

local function page(url, title, words)
  return { url = url, title = title, snippet = title, words = " " .. words .. " " }
end

test("robots rules are obeyed", function()
  local rules = index.robots("User-agent: *\nDisallow: /private\nAllow: /private/open")
  eq(index.allowed(rules, "/a"), true)
  eq(index.allowed(rules, "/private/x"), false)
  eq(index.allowed(rules, "/private/open"), true)
end)

test("a site is read without the pages it keeps back", function()
  fs.delete("/i/a")
  local answers = {
    ["https://a.craft/robots.txt"] = "User-agent: *\nDisallow: /hidden",
    ["https://a.craft/"] = '<title>Apples</title><a href="/hidden">h</a><a href="/pears">p</a>',
    ["https://a.craft/pears"] = "<title>Pears</title><p>green fruit</p>",
    ["https://a.craft/hidden"] = "<title>Secret</title>",
  }
  local asked = {}
  local held = assert(index.open("/i/a", { sleep = function() end, fetch = function(url)
    asked[url] = true
    return { status = answers[url] and 200 or 404, body = answers[url] or "",
      headers = { ["content-type"] = url:find("robots") and "text/plain" or "text/html" } }
  end }))
  eq(held:crawl("a.craft"), 2)
  eq(asked["https://a.craft/hidden"], nil)
  eq(held:search("fruit")[1].page.title, "Pears")
  eq(#held:search("secret"), 0)
end)

test("each site has its file, written only when its pages change", function()
  fs.delete("/i/b")
  local held = assert(index.open("/i/b", { perSite = 2 }))
  truthy(held:put(page("https://a.craft/", "A", "alpha")))
  truthy(held:put(page("https://b.craft/", "B", "beta")))
  eq(#fs.list("/i/b"), 2)
  local before = fs.attributes("/i/b/a.craft").modified
  sleep(0.1)
  truthy(held:put(page("https://a.craft/", "A", "alpha")))
  eq(fs.attributes("/i/b/a.craft").modified, before)
  truthy(held:put(page("https://a.craft/2", "A2", "alpha")))
  eq(select(2, held:put(page("https://a.craft/3", "A3", "alpha"))), "limit")
  eq(#assert(index.open("/i/b")):search("alpha"), 2)
  truthy(held:remove("a.craft"))
  eq(fs.exists("/i/b/a.craft"), false)
  eq(select(2, held:put({ url = "nowhere" })), "invalid")
end)

