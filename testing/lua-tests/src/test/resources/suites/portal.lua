-- trunkline.portal without a bank: local accounts, members stood in for, and books for the freeze.
local ledger = require("biz.ledger")
local portal = require("accounts.portal")
local sites = require("biz.site")

local function call(handlers, path, method, fields, cookies)
  local out = { text = "", status = 200 }
  local response = { status = 200, secure = true }
  function response.setHeader() end
  function response.setCookie(_, name, value) cookies[name] = value end
  function response.write(_, ...) out.text = out.text .. table.concat({ ... }) end
  function response.redirect(_, to) out.to = to end
  handlers[path]({ method = method, path = path, queryString = "", headers = {}, cookies = cookies, secure = true,
    remoteAddress = "10.0.0.2", form = method == "POST" and fields or {}, query = method == "GET" and fields or {} },
    response)
  out.status = response.status
  return out
end

local function site(more)
  fs.delete("/srv/t-portal")
  local options = { host = "club.craft", dir = "/srv/t-portal", config = { members = false } }
  for key, value in pairs(more or {}) do options[key] = value end
  local made = assert(sites.new(options))
  return made, made:mount({})
end

local function token(handlers, cookies, path)
  return call(handlers, path or "/", "GET", {}, cookies).text:match('name="_token" value="(%x+)"')
end

test("open an account, sign out, sign in, and be sent back to the page one wanted", function()
  local made, handlers = site()
  handlers["/door"] = made:guard(function(_, response, session) response:write("in as " .. session.data.name) end)
  local cookies = {}
  local asked = call(handlers, "/door", "GET", {}, cookies)
  truthy(asked.text:find("Sign in first.", 1, true), asked.text)
  local out = call(handlers, "/open", "POST", { _token = token(handlers, cookies, "/open"), name = "Ann",
    password = "long enough words" }, cookies)
  eq(out.to, "/door", "back where it was")
  truthy(call(handlers, "/door", "GET", {}, cookies).text:find("in as ann", 1, true))
  truthy(made:known("ann")) truthy(made:holder("ann")) truthy(made:identify("ann"):find("@club.craft", 1, true))
  call(handlers, "/out", "POST", { _token = token(handlers, cookies) }, cookies)
  eq(call(handlers, "/door", "GET", {}, cookies).text:find("in as", 1, true), nil)
  local back = call(handlers, "/", "POST", { _token = token(handlers, cookies), name = "ann",
    password = "long enough words" }, cookies)
  eq(back.to, "/door")
  truthy(made.checkout.exists(nil, "ann"))
end)

test("a form without its token changes nothing", function()
  local made, handlers = site()
  local out = call(handlers, "/open", "POST", { name = "ann", password = "long enough words" }, {})
  eq(out.status, 403) eq(made:known("ann"), false)
end)

test("taken and reserved names, and a closed site", function()
  local open = true
  local made, handlers = site({ owner = "sam", taken = function(name) return name == "admin" end,
    open = function() return open end })
  local cookies = {}
  for _, name in ipairs({ "cash", "sam", "admin" }) do
    local out = call(handlers, "/open", "POST", { _token = token(handlers, cookies, "/open"), name = name,
      password = "long enough words" }, cookies)
    truthy(out.text:find("That name is taken.", 1, true), name)
  end
  eq(made:known("sam"), false)
  local open_ = token(handlers, cookies, "/open")
  open = false
  eq(call(handlers, "/open", "POST", { _token = open_, name = "bob", password = "long enough words" }, cookies).status,
    403)
end)

test("a later member under an old name gets none of the earlier one's money", function()
  local books = ledger.open("/srv/t-portal-books")
  local forgot
  local made, handlers = site({ books = books, forget = function(name) forgot = name end, place = "the club" })
  local function visit(since)
    local session = { data = {}, token = "t" }
    made.sessions = { renew = function() end }
    local text, to = "", nil
    local response = { write = function(_, ...) text = text .. table.concat({ ... }) end,
      redirect = function(_, url) to = url end }
    made:enter({}, response, session, "ann", "tag", nil, since)
    return session.data.name, text, to
  end
  eq(visit(100), "ann") truthy(made:known("ann"))
  assert(books:post("pay", "cash", "ann", 5, "deposit"))
  local name, text = visit(math.floor(os.epoch("utc") / 1000) + 60)
  eq(forgot, "ann") eq(name, nil) truthy(text:find("Ask the owner of the club.", 1, true), text)
  truthy(books.settings.frozen.ann)
  eq(handlers["/signin/go"], nil)
end)

