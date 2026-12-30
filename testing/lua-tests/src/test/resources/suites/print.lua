-- The print queue with printers which are plain tables: paging, restarts, supplies, access and price.
local printserver = require("printing.server")
local auth = require("trunkline.auth")
local json = require("trunkline.json")
local crypto = trunkline.crypto

-- A printer as CC's behaves: a page is started, written and ejected; it keeps its page when the computer stops.
local function printer(paper)
  local p = { paper = paper or 99, ink = 99, tray = {}, page = nil, full = false }
  local function started() if not p.page then error("Page not started", 0) end end
  function p.newPage()
    if p.paper == 0 or p.ink == 0 then return false end
    p.paper, p.ink, p.page, p.y = p.paper - 1, p.ink - 1, {}, 1
    return true
  end
  function p.getPageSize() started() return 25, 21 end
  function p.setCursorPos(_, y) started() p.y = y end
  function p.write(text) started() p.page[p.y] = text end
  function p.setPageTitle(title) started() p.title = title end
  function p.endPage()
    started()
    if p.full then return false end
    p.tray[#p.tray + 1], p.page = p.page, nil
    return true
  end
  function p.getPaperLevel() return p.paper end
  function p.getInkLevel() return p.ink end
  return p
end

local dirs = 0
local function server(p, dir, settings)
  if not dir then dirs = dirs + 1 dir = "/t/print" .. dirs end
  local config = { access = "open" }
  for k, v in pairs(settings or {}) do config[k] = v end
  return assert(printserver.new(config, { data = dir, printers = function() return { top = p } end,
    localNetwork = function() return "10.0.0.5/24" end })), dir
end

local function run(s) for _ = 1, 40 do s:step() end end

local function submit(s, text, address, extra)
  local request = { op = "print", title = "T", text = text }
  for k, v in pairs(extra or {}) do request[k] = v end
  return s:handle(request, {}, address or "10.0.0.2")
end

local function state(s, id) return s:handle({ op = "job", id = id }, {}, "10.0.0.2") end

test("text is wrapped to 25 columns and 21 lines, within 16 pages", function()
  local pages = assert(printserver.paginate(("word "):rep(10) .. "\n" .. ("x"):rep(30)))
  eq(#pages, 1); eq(pages[1][1], "word word word word word"); eq(#pages[1], 4)
  eq(#printserver.paginate(("a\n"):rep(22)), 2)
  eq(#printserver.paginate("one\ftwo"), 2)
  eq(printserver.paginate(("a\n"):rep(21 * 16 + 1)), nil)
  eq(printserver.paginate("   "), nil)
  eq(printserver.paginate("caf\195\169\7")[1][1], "caf\233")
end)

test("copies come out in order; without paper the job waits and says so", function()
  local p = printer(2)
  local s = server(p)
  local reply = submit(s, "one\ftwo", nil, { copies = 2 })
  eq(reply.ok, true)
  run(s)
  eq(#p.tray, 2)
  eq(state(s, reply.job).reason, "out of paper"); eq(state(s, reply.job).printed, 2)
  eq(s:handle({ op = "status" }, {}, "10.0.0.2").paper, 0)
  p.paper = 5
  run(s)
  eq(state(s, reply.job).state, "done"); eq(#p.tray, 4)
  eq(p.tray[3][1]:match("%S+"), "one"); eq(p.tray[4][1]:match("%S+"), "two")
end)

test("a restart never prints an ejected page again", function()
  local p = printer()
  local s, dir = server(p)
  local reply = submit(s, "one\ftwo\fthree")
  -- The computer stops right after the second page left, before that could be written down.
  local eject, ejected = p.endPage, 0
  p.endPage = function()
    ejected = ejected + 1
    local ok = eject()
    if ejected == 2 then
      s.data = "/rom/nowhere"
    end
    return ok
  end
  s:step()
  pcall(s.step, s)
  p.endPage = eject
  eq(#p.tray, 2)
  local again = server(p, dir)
  run(again)
  eq(#p.tray, 3, "one, two and three once each")
  eq(state(again, reply.job).state, "done")
  eq(p.tray[3][1]:match("%S+"), "three")
end)

test("a half-written page is finished after a restart, a full tray only delays", function()
  local p = printer()
  local s, dir = server(p)
  submit(s, "only")
  p.full = true
  s:step()
  eq(#p.tray, 0); truthy(p.page)
  local again = server(p, dir)
  again:step()
  p.full = false
  run(again)
  eq(#p.tray, 1); eq(p.tray[1][1]:match("%S+"), "only")
end)

test("a full receipt list is not serialised once per dropped receipt", function()
  local keep = printserver.MAX_RECEIPT_BYTES
  printserver.MAX_RECEIPT_BYTES = 1500
  local s, dir = server(printer(999))
  for i = 1, 12 do
    submit(s, "a", "10.0.0." .. i)
    run(s)
  end
  local real, n = textutils.serialise, 0
  local kept = #s:receipts()
  truthy(kept > 3 and kept < 12, "at the limit: " .. kept)
  textutils.serialise = function(value, options)
    local text = real(value, options)
    -- Characters made for receipts: the whole list, or one of them.
    if options and options.compact and (value == s.receiptList or value.at) then n = n + #text end
    return text
  end
  local reply = submit(s, "a", "10.0.0.50")
  run(s)
  textutils.serialise = real
  printserver.MAX_RECEIPT_BYTES = keep
  eq(state(s, reply.job) and s:receipts(1)[1].id, reply.job)
  truthy(n < 600, n .. " characters serialised for one finished job")
  -- The file is read back the same, and fits.
  local again = server(printer(), dir)
  eq(#again:receipts(), #s:receipts()) eq(again:receipts(1)[1].id, reply.job)
  truthy(fs.getSize(dir .. "/receipts") <= 1500)
end)

test("the queue is bounded and jobs belong to who sent them", function()
  local s = server(printer(0))
  local first = submit(s, "a")
  for _ = 1, 3 do eq(submit(s, "a").ok, true) end
  eq(submit(s, "a").code, "limit")
  for i = 3, 9 do
    for _ = 1, 4 do submit(s, "a", "10.0.0." .. i) end
  end
  eq(submit(s, "a", "10.0.0.99").code, "queue_full")
  eq(s:handle({ op = "cancel", id = first.job }, {}, "10.0.0.66").code, "not_found")
  eq(s:handle({ op = "cancel", id = first.job }, {}, "10.0.0.2").ok, true)
  eq(state(s, first.job).state, "failed")
end)

local function login(s, session, account, password, address)
  local challenge = s:handle({ op = "challenge", account = account }, session, address)
  return auth.respond(password, challenge.salt, challenge.iterations, "print", challenge.server, account,
    challenge.nonce)
end

test("access: own network by default, listed networks, or accounts", function()
  local s = server(printer(), nil, { access = "networks" })
  eq(submit(s, "a", "10.0.0.9").ok, true); eq(submit(s, "a", "10.0.1.9").code, "denied")
  s = server(printer(), nil, { access = "networks", networks = { "10.0.1.0/24" } })
  eq(submit(s, "a", "10.0.1.9").ok, true); eq(submit(s, "a", "10.0.0.9").code, "denied")
  s = server(printer(), nil, { access = "accounts", accounts = { ann = auth.register("secret", 1000) } })
  eq(submit(s, "a").code, "denied")
  local session = {}
  local proof = login(s, session, "ann", "wrong", "10.0.0.2")
  eq(submit(s, "a", nil, { account = "ann", proof = proof }).code, "denied")
  proof = login(s, session, "ann", "secret", "10.0.0.2")
  eq(s:handle({ op = "print", text = "a", account = "ann", proof = proof }, session, "10.0.0.2").ok, true)
  eq(s:handle({ op = "print", text = "a", account = "ann", proof = proof }, session, "10.0.0.2").code, "denied")
end)

---------------------------------------------------------------------------- receipts, holding, refs
local function read(path) return require("trunkline.store").readTable(path) end

test("a finished job leaves no text behind, only a receipt which still answers", function()
  local p = printer()
  local s, dir = server(p)
  local reply = submit(s, "secret words")
  run(s)
  eq(fs.exists(dir .. "/jobs/" .. reply.job), false)
  eq(state(s, reply.job).state, "done"); eq(state(s, reply.job).printed, 1)
  eq(s:receipts()[1].id, reply.job)
  eq(require("trunkline.store").read(dir .. "/receipts"):find("secret words", 1, true), nil)
  local again = server(p, dir)
  eq(state(again, reply.job).state, "done")
  eq(#again:queue(), 0)
end)

test("the same ref from the same sender is the same job, before and after it printed", function()
  local p = printer()
  local s, dir = server(p)
  local first = submit(s, "once", nil, { ref = "letter-1" })
  eq(submit(s, "once", nil, { ref = "letter-1" }).job, first.job)
  run(s)
  eq(submit(server(p, dir), "once", nil, { ref = "letter-1" }).job, first.job)
  truthy(submit(s, "once", "10.0.0.3", { ref = "letter-1" }).job ~= first.job)
  eq(submit(s, "once", nil, { ref = "bad\nref" }).code, "invalid")
end)

test("a quote costs nothing and creates nothing", function()
  local s = server(printer(), nil, { price = 3, billing = "manual" })
  local quote = s:handle({ op = "quote", text = "one\ftwo", copies = 2 }, {}, "10.0.0.2")
  eq(quote.sheets, 4); eq(quote.total, 12); eq(quote.mode, "manual")
  eq(#s:queue(), 0)
end)

test("a held job waits for its release", function()
  local p = printer()
  local s = server(p)
  local reply = submit(s, "later", nil, { hold = true })
  eq(reply.state, "held")
  run(s)
  eq(#p.tray, 0)
  eq(s:handle({ op = "release", id = reply.job }, {}, "10.0.0.66").code, "not_found")
  eq(s:handle({ op = "release", id = reply.job }, {}, "10.0.0.2").ok, true)
  run(s)
  eq(#p.tray, 1)
end)

test("with billing by hand a priced job waits for the owner, not the customer", function()
  local p = printer()
  local s, dir = server(p, nil, { price = 2, billing = "manual" })
  local reply = submit(s, "pay me")
  eq(reply.state, "held")
  eq(state(s, reply.job).reason, "waiting for payment")
  eq(s:handle({ op = "release", id = reply.job }, {}, "10.0.0.2").ok, true)
  run(s)
  eq(#p.tray, 0, "the customer cannot release an unpaid job")
  assert(printserver.command(dir, "release", reply.job))
  run(s)
  eq(#p.tray, 1)
end)

---------------------------------------------------------------------------- price, accounts
test("removing an account fails its jobs", function()
  local s = server(printer(), nil, { accounts = { ann = auth.register("secret", 1000) } })
  local session = {}
  local proof = login(s, session, "ann", "secret", "10.0.0.2")
  local reply = s:handle({ op = "print", text = "one", hold = true, account = "ann", proof = proof },
    session, "10.0.0.2")
  eq(reply.state, "held")
  local config = {}
  for k, v in pairs(s.config) do config[k] = v end
  config.accounts = {}
  assert(s:apply(config))
  eq(#s:queue(), 0)
  eq(state(s, reply.job).state, "failed")
end)

