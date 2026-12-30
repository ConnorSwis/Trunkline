-- Uids (internet contract section 2) and call records (section 4).
local ids = require("trunkline.id")
local store = require("trunkline.store")
local web = require("trunkline.web")
local members = require("accounts.members")
local portal = require("accounts.portal")
local cdr = require("pbx.cdr")

local HOST = "members.a.craft"

local config = members.defaults()
config.domain, config.host, config.data, config.iterations = "a.craft", HOST, "/srv/idm", 1

test("uids are 17 characters, and a global one names its issuer", function()
  local uid = ids.new()
  truthy(uid:match("^a%x+$"))
  eq(#uid, 17)
  truthy(uid ~= ids.new())
  local global = ids.global(uid, "a.craft")
  eq(global, uid .. "@a.craft")
  local parsed, issuer = ids.parse(global)
  eq(parsed, uid); eq(issuer, "a.craft")
  eq(ids.parse(uid), uid)
  eq(select(2, ids.parse("ada")), "invalid")
  eq(select(2, ids.global("ada", "a.craft")), "invalid")
  eq(#ids.op(), 32)
  local op, at = ids.op(60)
  eq(#op, 32)
  eq(tonumber(op:sub(1, 8), 16), at)
  eq(select(2, ids.op(0)), "invalid")
end)

test("a member keeps a uid, and a successor gets another", function()
  local db = members.open(config)
  assert(db:add({ name = "boss", password = "secret99" }))
  local first = assert(db:add({ name = "ada", password = "secret99" })).uid
  truthy(ids.isUid(first))
  eq(db:get("ada").uid, first)
  eq(db:wasRemoved("ada"), false)
  assert(db:remove("ada", "delete"))
  eq(db:wasRemoved("ada"), true)
  local second = assert(db:add({ name = "ada", password = "secret99" })).uid
  truthy(second ~= first)
end)

test("people of an older world are given a uid once, and services hear of it", function()
  local people = store.open("/srv/idm/people", { quota = 800000 })
  local data = store.open("/srv/idm", { quota = 700000 })
  assert(people:save("old", { name = "old", seq = 1, state = "active", roles = { "member" }, services = {} }))
  local meta = data:load("meta")
  local before = meta.seq
  meta.uids = nil
  assert(data:save("meta", meta))
  local db = members.open(config)
  local person = db:get("old")
  truthy(ids.isUid(person.uid))
  truthy(person.seq > before, "it counts as a change")
  eq(members.open(config):get("old").uid, person.uid)
  eq(data:load("meta").uids, true)
end)

test("local accounts have uids, and removal is remembered", function()
  local users = web.users("/srv/idu", { iterations = 1 })
  assert(users:register("ada", "secret99"))
  local first = users:uid("ada")
  truthy(ids.isUid(first))
  eq(users:uid("ADA"), first)
  eq(users:wasRemoved("ada"), false)
  assert(users:remove("ada"))
  eq(users:wasRemoved("ada"), true)
  eq(users:uid("ada"), nil)
  assert(users:register("ada", "secret99"))
  truthy(users:uid("ada") ~= first)
end)

local function roles(app, name)
  local out = {}
  for role in pairs(app:rolesOf(name)) do out[#out + 1] = role end
  table.sort(out)
  return table.concat(out, " ")
end

test("roles stay with the uid they were given to", function()
  local app = require("trunkline.app").new({ name = "idroles", members = false })
  assert(app.users:register("ada", "secret99"))
  assert(app:setRole("ada", "mod"))
  eq(roles(app, "ada"), "mod")
  assert(app.users:remove("ada"))
  eq(roles(app, "ada"), "")
  assert(app.users:register("ada", "secret99"))
  eq(roles(app, "ada"), "", "the successor inherits nothing")
  assert(app:setRole("ada", "helper"))
  eq(roles(app, "ada"), "helper")
  assert(app:setRole("zed", "mod"))
  assert(app.users:register("zed", "secret99"))
  eq(roles(app, "zed"), "mod", "given before the account was opened")
end)

test("a new holder of another domain's name gets only the roles set for them", function()
  local app = require("trunkline.app").new({ name = "idfar", members = false })
  local name = "bob@other.craft"
  local function held(uid)
    local out = {}
    for role in pairs(app:_roles(name, uid)) do out[#out + 1] = role end
    table.sort(out)
    return table.concat(out, " ")
  end
  assert(app:setRole(name, "mod"))
  eq(held("a1111111111111111"), "mod")
  eq(held("a2222222222222222"), "")
  assert(app:setRole(name, "helper"))
  eq(held("a2222222222222222"), "helper", "nothing of the earlier holder's")
  assert(app:setRole(name, "helper", false))
  eq(app:_row(name), false, "a row without roles is gone")
  assert(app:setRole(name, "mod"))
  eq(held("a3333333333333333"), "mod")
end)

test("a member session ends when the name has another uid", function()
  local accounts = portal.accounts({ members = false }, "bank.craft")
  accounts.members = { active = function(_, name) return { name = name, uid = "a0000000000000005", tag = "t" } end }
  truthy(accounts:person("ada", "t", "a0000000000000005"))
  truthy(accounts:person("ada", "t"))
  eq(accounts:person("ada", "t", "a0000000000000006"), nil)
end)

---------------------------------------------------------------------------- call records
local time = 1000
local told = {}
local events = { emit = function(_, type_, data) told[#told + 1] = { type = type_, data = data } end }

local function records(dir, options)
  options = options or {}
  options.clock = function() return time end
  options.events = events
  return assert(cdr.open(dir, options))
end

local function report(store_, call, side, state, talk, held, extra)
  local from = side == "out" and "600@a.craft" or "601@a.craft"
  local message = { call = call, from = from, peer = "x", side = side, state = state, talk = talk, held = held }
  for key, value in pairs(extra or {}) do message[key] = value end
  return store_:report(message, side == "out" and "600" or "601", { sid = "0123456789abcdef" })
end

local CALL = "11111111-2222-3333-4444-555555555555"

test("one record per leg, and the smaller talk time counts", function()
  local r = records("/srv/cdr1")
  eq(select(2, report(r, CALL, "out", "answered", 0, 0)), "not_found", "not redirected here")
  assert(r:introduced(CALL, "600@a.craft", "601"))
  time = time + 2
  assert(report(r, CALL, "out", "answered", 0, 0))
  assert(report(r, CALL, "in", "answered", 0, 0))
  eq(told[#told].type, "call.answered")
  eq(r:stats().running, 1)
  time = time + 100
  assert(report(r, CALL, "out", "ended", 90, 5, { reason = "hangup" }))
  assert(report(r, CALL, "in", "ended", 80, 5, { reason = "hangup" }))
  local record = assert(r:get(CALL))
  eq(record.talkSec, 80); eq(record.heldSec, 5); eq(record.reason, "hangup")
  eq(record.sid, "0123456789abcdef")
  eq(told[#told].type, "call.ended")
  eq(r:stats().running, 0)
  truthy(report(r, CALL, "out", "ended", 1, 0), "a repeat changes nothing")
  eq(r:get(CALL).talkSec, 80)
end)

test("only the caller's number can report as the caller, and a time cannot exceed the call", function()
  local r = records("/srv/cdr2")
  assert(r:introduced(CALL, "600@a.craft", "601"))
  local message = { call = CALL, from = "666", peer = "x", side = "out", state = "answered", talk = 0, held = 0 }
  eq(select(2, r:report(message, "666")), "denied")
  eq(select(2, r:report(message, "600")), "denied")
  time = time + 10
  assert(report(r, CALL, "out", "ended", 100000, 0))
  time = time + 11
  r:tick()
  eq(r:get(CALL).talkSec, 15)
end)

test("a silent phone closes the record as lost, also after a restart", function()
  local r = records("/srv/cdr3")
  assert(r:introduced(CALL, "600@a.craft", "601"))
  time = time + 1
  assert(report(r, CALL, "out", "answered", 0, 0))
  time = time + 60
  assert(report(r, CALL, "out", "up", 60, 0, { conference = true, prev = "99999999-0000" }))
  assert(r:flush())
  time = time + 200
  local again = records("/srv/cdr3")
  eq(again:tick(), nil, "nothing left to wait for")
  local record = assert(again:get(CALL))
  eq(record.reason, "lost"); eq(record.talkSec, 60); eq(record.conference, true); eq(record.prev, "99999999-0000")
end)

test("finished records rotate and say so; running ones are limited", function()
  local r = records("/srv/cdr4", { maxClosed = 2, maxOpen = 1 })
  for i = 1, 3 do
    local call = ("%08d-0000"):format(i)
    assert(r:introduced(call, "600@a.craft", "601"))
    assert(report(r, call, "out", "answered", 0, 0))
    assert(report(r, call, "out", "ended", 0, 0))
    time = time + 11
    r:tick()
  end
  local list, next_, gap = r:list({})
  eq(#list, 2); eq(next_, 3); eq(gap, true); eq(r:stats().dropped, 1)
  eq(select(3, r:list({ since = 2 })), false)
  assert(r:introduced("aaaaaaaa-1", "600@a.craft", "601"))
  assert(r:introduced("aaaaaaaa-2", "600@a.craft", "601"))
  assert(report(r, "aaaaaaaa-1", "out", "answered", 0, 0))
  eq(select(2, report(r, "aaaaaaaa-2", "out", "answered", 0, 0)), "limit")
  eq(r:stats().unrecorded, 1)
end)

test("a subscriber id lasts as long as the assignment of the number", function()
  local r = records("/srv/cdr5")
  local first = assert(r:sid("600", "a0000000000000001"))
  eq(#first, 16)
  eq(r:sid("600", "a0000000000000001"), first)
  local second = r:sid("600", "a0000000000000002")
  truthy(second ~= first)
  assert(r:release("600"))
  truthy(r:sid("600", "a0000000000000002") ~= second)
end)
