-- A computer with the network card A: everything a program hears of the network, and a phone line.
run(function()
  local nic = device("trunkline_nic")
  ok(nic.unlock("pw"))
  label(nic)
  local v = stage("net")
  local function event(name, matching)
    local deadline = os.startTimer(60)
    while true do
      local got = table.pack(os.pullEvent())
      if got[1] == name and (not matching or matching(table.unpack(got, 2, got.n))) then
        return table.unpack(got, 2, got.n)
      end
      if got[1] == "timer" and got[2] == deadline then error("no " .. name) end
    end
  end
  local t = _G.trunkline
  local ping = assert(t.ping(v.b))
  event("trunkline_ping", function(id) return id == ping end)
  local lost = assert(t.ping("10.99.99.99"))
  event("trunkline_ping", function(id) return id == lost end)
  local trace = assert(t.trace(v.b))
  event("trunkline_trace", function(id) return id == trace end)
  local none = assert(t.trace("10.99.99.99"))
  event("trunkline_trace", function(id) return id == none end)

  local refused = assert(t.connect(v.b, 9))
  event("trunkline_closed", function(sid) return sid == refused end)
  local s = assert(t.connect(v.b, 7))
  event("trunkline_connected", function(sid) return sid == s end)
  assert(t.send(s, "hello"))
  event("trunkline_readable", function(sid) return sid == s end)
  t.receive(s)
  t.close(s)

  local datagrams = assert(t.datagramOpen())
  assert(t.datagramSend(datagrams, v.b, 5000, "hello"))
  event("trunkline_datagram", function(sid) return sid == datagrams end)

  -- The other side reads nothing for a while: the window fills, and empties again.
  local full = assert(t.connect(v.b, 8))
  event("trunkline_connected", function(sid) return sid == full end)
  local chunk = string.rep("x", 4096)
  for _ = 1, 200 do
    local sent = assert(t.send(full, chunk))
    if sent < #chunk then break end
  end
  event("trunkline_writable", function(sid) return sid == full end)
  t.close(full)

  local journal = assert(require("trunkline.events").open())
  assert(journal:emit("custom.door.opened", { who = "Ann" }, { subject = "front" }))
  local events = require("trunkline.events")
  local key, id, time, body = "a-shared-key-of-16", "abc123", tostring(math.floor(os.epoch("utc") / 1000)), "{\"who\":\"Ann\"}"
  local handler = events.receiver(key, nil, "/hooks")
  local answer = { setHeader = function() end, send = function() end }
  handler({ method = "POST", body = body, headers = { ["x-trunkline-id"] = id, ["x-trunkline-time"] = time,
    ["x-trunkline-event"] = "door.opened",
    ["x-trunkline-signature"] = events.signature(key, id, time, "door.opened", body) } }, answer)
  assert(answer.status == 200, "the hook was refused")

  assert(t.phoneConfigure({ number = "200" }))
  assert(t.phoneDial("ip:" .. v.p2))
  sleep(3)
  t.phoneHangup()
  sleep(1)
  ok(nic.info())
  ok(nic.diagnose())

  -- The test breaks the cable, and puts it back.
  os.setComputerLabel("at cut")
  event("trunkline_link", function(_, up) return up == false end)
  os.setComputerLabel("at mend")
  event("trunkline_link", function(_, up) return up == true end)
  stage("end")
  ok(nic.factoryReset())
end)
