-- trunkline.line: the customer's side of the access protocol (docs/protocols/access.md). It finds the provider of
-- this home's or phone's line and asks it for service. It keeps no password unless the program saves one.
--
--   local line = require("trunkline.line")
--   line.state()                      --> {state, wan, gateway, portal} or nil
--   local session = line.open()       -- secure stream to the provider, hello done
--   session:login("sam", "secret")    session:offer()    session:activate("home")
--   session:status()                  session:renew()    session:release()     session:close()
--
-- Failures are nil, code, message.

local auth = require("trunkline.auth")
local wire = require("trunkline.wire")

local line = {}

line.PORT = 7443

--- What this computer's line says about itself: state "none", "restricted", "active" or "fault", the outside address,
-- the gateway and the provider's portal. nil when this computer is not behind a home router or on a mobile line.
function line.state()
  local ok, provision = pcall(_G.trunkline.provision)
  if ok and type(provision) == "table" and type(provision.line) == "table" then return provision.line end
  return nil, "no_line", "this computer is not behind a home router"
end

--- The host of a portal address: its name without scheme, port or path.
function line.host(portal)
  if type(portal) ~= "string" then return nil end
  local host = portal:gsub("^%a[%w+.-]*://", ""):match("^([%w_%-%.]+)")
  return host ~= "" and host or nil
end

--- The provider's sign-in host, or nil, code, message.
function line.provider()
  local state = line.state()
  local portal = state and state.portal
  -- A computer wired to the access network itself has the portal on its interface.
  if not portal then
    for _, info in pairs(_G.trunkline.interfaces()) do portal = portal or info.portal end
  end
  local host = line.host(portal)
  if not host then return nil, "no_portal", "this provider offers no sign-in over the network" end
  return host
end

local Session = {}
Session.__index = Session

--- Connects and says hello. options: host (instead of the line's provider), port, timeout.
-- The session has .hello = {provider, server, line, session, terms?, guests?}.
function line.open(options)
  options = options or {}
  local host, code, message = options.host, nil, nil
  if not host then host, code, message = line.provider() end
  if not host then return nil, code, message end
  local conn
  conn, code, message = require("trunkline.secure").connect(host, options.port or line.PORT, options.timeout or 10)
  if not conn then return nil, code, message end
  local session = setmetatable({ peer = wire.new(conn, options), host = host }, Session)
  session.hello, code, message = session.peer:request("hello", { client = "line/1" })
  if not session.hello then
    conn:close()
    return nil, code, message
  end
  return session
end

--- Proves the password of an account without sending it.
function Session:login(account, password)
  local challenge, code, message = self.peer:request("challenge", { account = account })
  if not challenge then return nil, code, message end
  if type(challenge.salt) ~= "string" or type(challenge.nonce) ~= "string" then
    return nil, "bad_request", "the provider's challenge is incomplete"
  end
  local proof
  proof, code, message = auth.respond(password, challenge.salt, challenge.iterations, "access", self.host, account,
    challenge.nonce)
  if not proof then return nil, code, message end
  local reply
  reply, code, message = self.peer:request("proof", { account = account, proof = proof })
  if not reply then return nil, code, message end
  self.account = account
  return reply
end

--- Makes an account, where the provider lets people do that.
function Session:register(account, password)
  local record, code, message = auth.register(password)
  if not record then return nil, code, message end
  return self.peer:request("register", { account = account, salt = record.salt, verifier = record.verifier,
    iterations = record.iterations })
end

--- {plans = {{plan, name, price, downRate, upRate, bytes, seconds, data, voice, text}}, balance?}
function Session:offer()
  return self.peer:request("offer")
end

-- order: give the same one again after a lost reply, and nothing is bought twice.
function Session:activate(plan, order)
  return self.peer:request("activate", { plan = plan, order = order or wire.newId() }, 20)
end

function Session:renew(plan, order)
  return self.peer:request("renew", { plan = plan, order = order or wire.newId() }, 20)
end

function Session:status()
  return self.peer:request("status")
end

function Session:release()
  return self.peer:request("release")
end

function Session:close()
  return self.peer:close()
end

return line
