-- line: show the line of this home and sign in with its provider (docs/protocols/access.md).
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... }, { account = true, host = true })
if flags.help then
  print("line              show the line")
  print("line signin       sign in")
  print("line status       ask the provider")
  print("line release      end service")
  print("  --account <name> --host <h>")
  return
end
if not ui.requireNetwork() then return end
local line = require("trunkline.line")
local store = require("trunkline.store")
-- The account name only; a password is typed each time.
local SAVED = "/.trunkline/line.cfg"
local saved = store.readTable(SAVED, {}) or {}
local command = argv[1] or "show"

local state = line.state()
local function show()
  if not state then
    print("No home line here. A computer behind a")
    print("home router, or a phone, has one.")
    return
  end
  local words = { none = "no line", restricted = "connected, not signed up", active = "in service",
    fault = "waiting for the provider" }
  print("Line: " .. (words[state.state] or tostring(state.state)))
  if state.wan then print("Outside address " .. state.wan) end
  if state.portal then print("Provider " .. tostring(line.host(state.portal))) end
  if state.state == "none" then print("Check the cable from your router to the provider.") end
  if state.state == "restricted" then print("Next: line signin") end
end

if command == "show" then return show() end
if command ~= "signin" and command ~= "status" and command ~= "release" then
  return ui.fail("no command " .. command, "invalid", "line --help")
end

local hints = { no_portal = "Ask your provider how to sign up.", untrusted = "Do not type a password here.",
  no_line = "The provider does not see your line.", denied = "Check the account and password.",
  timeout = "The provider's computer may be off." }
local function failed(code, message) ui.fail(tostring(message), code, hints[code]) end

local session, code, message = line.open({ host = flags.host })
if not session then return failed(code, message) end

local function sizes(reply)
  if not reply.active then return print("No service on this line.") end
  print("In service" .. (reply.plan and ": " .. tostring(reply.plan) or ""))
  if (reply.remaining or -1) >= 0 then print(("%d kB left"):format(reply.remaining / 1024)) end
  if (reply["until"] or 0) > 0 then
    print(("%d minutes left"):format(math.max(0, (reply["until"] - os.epoch("utc")) / 60000)))
  end
  if reply.balance then print("Credit " .. tostring(reply.balance)) end
end

local function signIn()
  local name = flags.account or ui.ask("Account (Enter: none)", saved.account)
  if name == "" then return true end
  write("Password: ")
  local password = ui.fromDisplay(read("*") or "")
  local ok, why, text = session:login(name, password)
  if not ok and why == "not_found" and session.hello.register
      and ui.confirm("No such account. Make it?", false) then
    ok, why, text = session:register(name, password)
    if ok then ok, why, text = session:login(name, password) end
  end
  if not ok then
    failed(why, text)
    return false
  end
  store.writeTable(SAVED, { account = name })
  return true
end

local function run()
  print("Provider: " .. tostring(session.hello.provider))
  if session.hello.terms then print(session.hello.terms) end
  if not signIn() then return end
  if command == "status" then
    local reply, why, text = session:status()
    if not reply then return failed(why, text) end
    return sizes(reply)
  elseif command == "release" then
    local reply, why, text = session:release()
    if not reply then return failed(why, text) end
    return print("Released.")
  end
  local offer, why, text = session:offer()
  if not offer then return failed(why, text) end
  local plans = offer.plans or {}
  if #plans == 0 then return print("Nothing is offered.") end
  local labels = {}
  for i, plan in ipairs(plans) do
    labels[i] = tostring(plan.name or plan.plan) .. ((plan.price or 0) > 0 and " (" .. plan.price .. ")" or " (free)")
  end
  if offer.balance then print("Credit " .. offer.balance) end
  local plan = plans[ui.choose("Which one?", labels)]
  -- One order id for this purchase: a second try after a lost reply buys nothing twice.
  local order = require("trunkline.wire").newId()
  local reply
  reply, why, text = session:activate(plan.plan, order)
  if not reply and (why == "timeout" or why == "closed") then
    session:close()
    local again
    again, why, text = line.open({ host = flags.host })
    if not again then return failed(why, text) end
    session = again
    if not signIn() then return end
    reply, why, text = session:activate(plan.plan, order)
  end
  if not reply then return failed(why, text) end
  sizes(reply)
end

local ok, problem = pcall(run)
session:close()
if not ok then error(problem, 0) end
