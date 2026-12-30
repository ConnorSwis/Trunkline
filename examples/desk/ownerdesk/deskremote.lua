-- Trunkline: desk sections of other computers (docs/DESK.md).
--
-- The other computer joins with a one-time code and then asks the desk every few seconds, over https and signed
-- with its own key: it sends what its sections show and the results of what it was asked to do, and gets the next
-- things to do. The desk never connects to it, so it needs no name or certificate.
local desk = require("ownerdesk.desk")
local store = require("trunkline.store")
local json = require("trunkline.json")
local limit = require("trunkline.limit")

local remote = {}

remote.PREFIX = "trunkline-desk-v1"
remote.PATH = "/desk/agent"
remote.FILE = "/etc/desk-agent.cfg"
remote.CODE_SECONDS = 600
remote.MAX_COMPUTERS = 16
remote.EVERY = 3
remote.AWAY = 30          -- seconds without a word before a computer counts as away
remote.WAIT = 8           -- how long a page waits for the answer
remote.EXPIRE = 60        -- an action nobody fetched by then is dropped
local MAX_BODY = 131072
local LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

local function crypto() return require("trunkline.net").raw().crypto end
local function seconds() return math.floor(os.epoch("utc") / 1000) end
local function hex(bytes) return crypto().toHex(bytes) end
local function cleanCode(text) return (tostring(text or ""):upper():gsub("[^%w]", "")) end

local function data(config) return store.open(config.data, { quota = 65536 }) end
local function snapshots(config) return store.open(fs.combine(config.data, "remote"), { quota = 1048576 }) end
local function queues(config) return store.open(fs.combine(config.data, "queue"), { quota = 131072 }) end
local function results(config) return store.open(fs.combine(config.data, "results"), { quota = 65536 }) end

---------------------------------------------------------------------------- the desk's side
--- The joined computers: {[id] = {name, key, added}}.
function remote.computers(config)
  return data(config):load("computers") or {}
end

--- A code another computer types to join this desk: single use, 10 minutes.
function remote.code(config, who)
  local bytes, out = crypto().randomBytes(8), {}
  for i = 1, 8 do
    local at = bytes:byte(i) % #LETTERS + 1
    out[i] = LETTERS:sub(at, at)
  end
  local text = table.concat(out)
  local ok, why, message = data(config):save("code",
    { hash = hex(crypto().sha256(text)), expires = seconds() + remote.CODE_SECONDS, tries = 0 })
  if not ok then return nil, why, message end
  desk.journal(config, who, "made a code for another computer")
  return text
end

--- For a program on the desk computer which already gave codes to the other computers itself (the
-- demonstration): each works once, within seconds_.
function remote.expect(config, codes, seconds_, who)
  local waiting = data(config):load("expected") or {}
  for _, text in ipairs(codes) do
    text = cleanCode(text)
    if #text < 8 then return nil, "invalid", "a join code has 8 characters or more" end
    waiting[hex(crypto().sha256(text))] = seconds() + seconds_
  end
  local ok, why, message = data(config):save("expected", waiting)
  if not ok then return nil, why, message end
  desk.journal(config, who, "expects " .. #codes .. " computers")
  return true
end

function remote.drop(config, id, who)
  local computers = remote.computers(config)
  if not computers[id] then return nil, "not_found", "no such computer" end
  computers[id] = nil
  local ok, why, message = data(config):save("computers", computers)
  if not ok then return nil, why, message end
  snapshots(config):delete(id)
  queues(config):delete(id)
  desk.journal(config, who, "removed computer " .. id)
  return true
end

local function signedText(host, op, time, body)
  return table.concat({ remote.PREFIX, host, op, ("%.0f"):format(time), body }, "\n")
end

local function verified(key, text, signature)
  local public, sig = crypto().fromHex(key or ""), crypto().fromHex(signature or "")
  return public ~= nil and sig ~= nil and #public == 32 and #sig == 64
    and crypto().ed25519Verify(public, text, sig) == true
end

local function failure(code, message) return { ok = false, code = code, message = message } end

local joins = limit.new(5, 60)
local asks = limit.new(90, 60)

-- Only the shape the desk knows is kept.
local function cleanSections(list)
  local out = {}
  for i = 1, math.min(type(list) == "table" and #list or 0, 12) do
    local section = list[i]
    if type(section) == "table" and desk.validId(section.id) then
      local actions, count = {}, 0
      for name, action in pairs(type(section.actions) == "table" and section.actions or {}) do
        if desk.validId(name) and type(action) == "table" and count < 32 then
          count = count + 1
          local fields = {}
          for j = 1, math.min(type(action.fields) == "table" and #action.fields or 0, 8) do
            local field = action.fields[j]
            if type(field) == "table" and desk.validId(field.name) then
              local options
              if type(field.options) == "table" then
                options = {}
                for k = 1, math.min(#field.options, 32) do options[k] = desk.text(field.options[k], 64) end
              end
              fields[#fields + 1] = { name = field.name, label = desk.text(field.label, 60),
                type = (field.type == "password" or field.type == "select" and options) and field.type or nil,
                options = options, value = desk.text(field.value, 100), required = field.required == true,
                max = math.min(tonumber(field.max) or 200, 200) }
            end
          end
          actions[name] = { label = desk.text(action.label, 40) or name, fields = fields,
            confirm = desk.text(action.confirm, 120), role = action.role == "owner" and "owner" or "staff" }
        end
      end
      out[#out + 1] = { id = section.id, title = desk.text(section.title, 24) or section.id,
        role = section.role == "owner" and "owner" or "staff", actions = actions,
        view = desk.clean(section.view, actions, "owner") }
    end
  end
  return out
end

--- Answer one request of another computer. request: {id?, op, time, body (JSON text), sig}.
function remote.handle(config, host, request, address)
  if type(request) ~= "table" or type(request.op) ~= "string" or type(request.body) ~= "string"
      or type(request.time) ~= "number" or type(request.sig) ~= "string" then
    return failure("invalid", "bad request")
  end
  if math.abs(request.time - seconds()) > 60 then return failure("expired", "that request is too old") end
  local body = json.decode(request.body, MAX_BODY)
  if not body then return failure("invalid", "bad request") end
  local text = signedText(host, request.op, request.time, request.body)
  if request.op == "join" then
    if not joins:take(tostring(address)) then return failure("rate_limited", "too many tries") end
    local given = hex(crypto().sha256(cleanCode(body.code)))
    local expected = data(config):load("expected") or {}
    local waited = (expected[given] or 0) > seconds()
    local code = not waited and data(config):load("code")
    if not waited then
      if not code or code.expires <= seconds() then return failure("code", "that code is not valid") end
      if given ~= code.hash then
        code.tries = code.tries + 1
        if code.tries >= 5 then data(config):delete("code") else data(config):save("code", code) end
        return failure("code", "that code is not valid")
      end
    end
    if type(body.key) ~= "string" or not verified(body.key, text, request.sig) then
      return failure("denied", "bad signature")
    end
    local computers, count = remote.computers(config), 0
    for _ in pairs(computers) do count = count + 1 end
    if count >= remote.MAX_COMPUTERS then return failure("limit", "too many computers; remove one") end
    local id = hex(crypto().randomBytes(4))
    local name = desk.text(body.name, 24) or id
    computers[id] = { name = name, key = body.key, added = seconds() }
    local ok, why, message = data(config):save("computers", computers)
    if not ok then return failure(why, message) end
    if waited then
      expected[given] = nil
      data(config):save("expected", expected)
    else
      data(config):delete("code")
    end
    desk.journal(config, name, "joined the desk")
    return { ok = true, id = id }
  end
  local computer = type(request.id) == "string" and remote.computers(config)[request.id]
  if not computer or not verified(computer.key, text, request.sig) then
    return failure("denied", "unknown computer")
  end
  if not asks:take(request.id) then return failure("rate_limited", "too many requests") end
  if request.op ~= "sync" then return failure("invalid", "unknown request") end
  local id = request.id
  local ok, why, message = snapshots(config):save(id, { at = seconds(), sections = cleanSections(body.sections) })
  if not ok then return failure(why, message) end
  for i = 1, math.min(type(body.results) == "table" and #body.results or 0, 8) do
    local result = body.results[i]
    if type(result) == "table" and type(result.n) == "string" and result.n:match("^%x+$") and #result.n <= 16 then
      results(config):save(id .. "-" .. result.n, { ok = result.ok == true, message = desk.text(result.message),
        at = seconds() })
    end
  end
  local waiting = queues(config):load(id) or {}
  local actions = {}
  for _, entry in ipairs(waiting) do
    if seconds() - entry.at <= remote.EXPIRE and #actions < 8 then actions[#actions + 1] = entry end
  end
  if #waiting > 0 then queues(config):delete(id) end
  return { ok = true, actions = json.array(actions) }
end

-- Send an action to a computer and wait a little for what became of it.
local function ask(config, id, entry)
  local queue = queues(config):load(id) or {}
  local kept = {}
  for _, old in ipairs(queue) do
    if seconds() - old.at <= remote.EXPIRE then kept[#kept + 1] = old end
  end
  if #kept >= 8 then return nil, "Too much is waiting for that computer." end
  local store_ = results(config)
  for _, name in ipairs(store_:list()) do
    local old = store_:load(name)
    if not old or seconds() - (old.at or 0) > 120 then store_:delete(name) end
  end
  entry.n, entry.at = hex(crypto().randomBytes(6)), seconds()
  kept[#kept + 1] = entry
  local ok, _, message = queues(config):save(id, kept)
  if not ok then return nil, message end
  local deadline = os.clock() + remote.WAIT
  while os.clock() < deadline do
    sleep(0.5)
    local result = store_:load(id .. "-" .. entry.n)
    if result then
      store_:delete(id .. "-" .. entry.n)
      if result.ok then return result.message or "Done." end
      return nil, result.message
    end
  end
  return "Sent. That computer has not answered yet."
end

--- The sections of the joined computers, for the desk to show.
function remote.sections(config)
  local out, ids = {}, {}
  local computers = remote.computers(config)
  for id in pairs(computers) do ids[#ids + 1] = id end
  table.sort(ids)
  for _, id in ipairs(ids) do
    local snapshot = snapshots(config):load(id)
    for _, section in ipairs(snapshot and snapshot.sections or {}) do
      local away = seconds() - snapshot.at > remote.AWAY
      local actions = {}
      for name, action in pairs(section.actions) do
        actions[name] = { label = action.label, fields = action.fields, confirm = action.confirm,
          role = action.role, quiet = name:match("^next%-%d+$") ~= nil or name:match("^prev%-%d+$") ~= nil,
          run = function(values, ctx)
            if away then return nil, "That computer is not answering." end
            return ask(config, id, { section = section.id, action = name, values = values, row = ctx.row,
              who = ctx.who, role = ctx.role })
          end }
      end
      local view = section.view
      if away then
        view = { figures = view.figures, lists = view.lists,
          notes = { "This computer is not answering. This is what it said last." } }
      end
      out[#out + 1] = { id = ("c" .. id .. "-" .. section.id):sub(1, 32),
        title = (computers[id].name .. ": " .. section.title):sub(1, 24), role = section.role, actions = actions,
        view = function() return view end }
    end
  end
  return out
end

---------------------------------------------------------------------------- the other computer's side
local function settings()
  local saved = store.readTable(remote.FILE, {})
  if saved and saved.host and saved.seed then return saved end
end
remote.settings = settings

local function send(host, seed, id, op, body)
  local http = require("trunkline.http")
  local text, time = json.encode(body), seconds()
  local request = { id = id, op = op, time = time, body = text,
    sig = hex(crypto().ed25519Sign(crypto().fromHex(seed), signedText(host, op, time, text))) }
  local response, why, message = http.request({ url = "https://" .. host .. remote.PATH, method = "POST",
    body = json.encode(request), headers = { ["Content-Type"] = "application/json" }, timeout = 10 })
  if not response then return nil, why, message end
  local reply = json.decode(response.body, MAX_BODY)
  if not reply then return nil, "unreachable", host .. " has no desk" end
  if not reply.ok then return nil, tostring(reply.code), tostring(reply.message) end
  return reply
end

--- Join the desk at host with a code from 'desk code'.
function remote.join(host, code, name)
  host = require("trunkline.dns").parseName(host or "")
  if not host then return nil, "invalid", "give the desk's host name" end
  local seed, public = crypto().ed25519KeyPair()
  seed, public = hex(seed), hex(public)
  local reply, why, message = send(host, seed, nil, "join", { code = cleanCode(code), key = public,
    name = name or os.getComputerLabel() or ("computer " .. os.getComputerID()) })
  if not reply then return nil, why, message end
  local ok
  ok, why, message = store.writeTable(remote.FILE, { host = host, seed = seed, id = reply.id })
  if not ok then return nil, why, message end
  return true
end

function remote.leave() fs.delete(remote.FILE) end

local function snapshot(open)
  local out = {}
  for _, section in ipairs(open.sections) do
    -- First the view: it adds the page buttons of long lists to the section's actions.
    local view = open:view(section.id, { role = "owner" })
    local actions = {}
    for name, action in pairs(section.actions) do
      actions[name] = { label = action.label, fields = action.fields, confirm = action.confirm,
        role = action.role or section.role }
    end
    if view then
      for _, list in ipairs(view.lists) do
        while #list.rows > 60 do table.remove(list.rows) end
      end
      out[#out + 1] = { id = section.id, title = section.title, role = section.role, actions = actions, view = view }
    end
  end
  return out
end

--- One turn: tell the desk what there is and do what it asks. results carries over to the next turn.
function remote.sync(saved, results_)
  local config = assert(desk.config())
  local open = desk.open({ config = config, remote = false })
  local reply, why, message = send(saved.host, saved.seed, saved.id, "sync",
    { sections = snapshot(open), results = results_ })
  if not reply then return nil, why, message end
  local done = {}
  for _, entry in ipairs(reply.actions or {}) do
    local result, _, problem = open:perform(entry.section, entry.action, entry.values or {},
      { who = tostring(entry.who) .. "@desk", role = entry.role == "owner" and "owner" or "staff", row = entry.row })
    done[#done + 1] = { n = entry.n, ok = result ~= nil, message = result or problem }
  end
  return done
end

--- Keep talking to the desk for ever. say(text) reports how it goes.
function remote.watch(say)
  local results_, last = {}, nil
  while true do
    local saved = settings()
    if not saved then return nil, "not_found", "not joined to a desk" end
    local done, _, message = remote.sync(saved, results_)
    local now = done and ("Connected to " .. saved.host) or ("Waiting: " .. tostring(message))
    if done then results_ = done end
    if now ~= last and say then say(now) end
    last = now
    sleep(done and #done > 0 and 0.2 or remote.EVERY)
  end
end

return remote
