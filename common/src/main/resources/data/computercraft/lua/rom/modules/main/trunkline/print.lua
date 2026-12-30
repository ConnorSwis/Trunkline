-- Trunkline: print on another computer's printer (a computer running 'printd'). Text only; it is printed
-- exactly as written, never run. Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local dns = require("trunkline.dns")
local auth = require("trunkline.auth")
local ui = require("trunkline.ui")

local print_ = {}

print_.PORT = 631

-- "name", "name:port" or an address. A domain may name its print server with SRV _print._stream.
local function open(printer, options)
  if type(printer) ~= "string" or printer == "" then return nil, "invalid", "which printer?" end
  local host, port = printer:match("^(.-):(%d+)$")
  host, port = host or printer, tonumber(port)
  if not port and not net.isAddress(host) then
    local records = dns.srv("_print._stream", host, { timeout = 3 })
    if records and records[1] then host, port = records[1].d, records[1].port end
  end
  return net.connect(host, port or print_.PORT, options and options.timeout or 10)
end

local function call(conn, request)
  local line, code, message = json.encode(request)
  if not line then return nil, code, message end
  local ok
  ok, code, message = conn:send(line .. "\n")
  if not ok then return nil, code, message end
  local answer
  answer, code, message = conn:readLine(10, 65536)
  if not answer then return nil, code, message end
  local reply = json.decode(answer)
  if not reply then return nil, "invalid", "the printer sent nonsense" end
  if reply.ok ~= true then return nil, tostring(reply.code or "error"), tostring(reply.message or reply.code) end
  return reply
end

-- Log in on this connection and add the proof to the request. options: account, password.
local function login(conn, request, options)
  if not (options and options.account) then return true end
  local challenge, code, message = call(conn, { op = "challenge", account = options.account })
  if not challenge then return nil, code, message end
  local proof
  proof, code, message = auth.respond(options.password or "", challenge.salt, challenge.iterations, "print",
    challenge.server, options.account, challenge.nonce)
  if not proof then return nil, code, message end
  request.account, request.proof = options.account, proof
  return true
end

local function once(printer, request, options)
  local conn, code, message = open(printer, options)
  if not conn then return nil, code, message end
  local reply
  local ok
  ok, code, message = login(conn, request, options)
  if ok then reply, code, message = call(conn, request) end
  conn:close()
  return reply, code, message
end

--- {name, printers, paper, ink, queue, price?, mode = "free"|"manual"}. With "manual" a job waits until the
-- printer's owner releases it.
function print_.status(printer, options)
  return once(printer, { op = "status" }, options)
end

local function utf(text)
  if utf8.len(text) then return text end
  return ui.fromDisplay(text)
end

--- What printing would cost, without printing: {pages, sheets, price, total, mode}. job: {text, copies?}. An
-- older print server answers "invalid".
function print_.quote(printer, job, options)
  if type(job) ~= "table" or type(job.text) ~= "string" then return nil, "invalid", "nothing to print" end
  local reply, code, message = once(printer, { op = "quote", text = utf(job.text), copies = job.copies },
    { timeout = options and options.timeout })
  if not reply then return nil, code, message end
  reply.ok = nil
  return reply
end

--- Queue text for printing. job: {title?, text, copies?, ref?, hold?}; options: account, password, timeout. Sending again with the same ref gives the same job. With hold it waits for print.release.
-- Returns the job id and its state.
function print_.submit(printer, job, options)
  if type(job) ~= "table" or type(job.text) ~= "string" then return nil, "invalid", "nothing to print" end
  local reply, code, message = once(printer, { op = "print", title = utf(tostring(job.title or "Document")),
    text = utf(job.text), copies = job.copies, ref = job.ref, hold = job.hold }, options)
  if not reply then return nil, code, message end
  return reply.job, reply.state
end

--- {state = "waiting"|"held"|"printing"|"done"|"failed", reason?, pages, printed, charged, total,
-- unsure?}
function print_.job(printer, id, options)
  return once(printer, { op = "job", id = id }, options)
end

--- Let a job held with hold = true go. A job of an account needs that account's login. Returns the new state.
function print_.release(printer, id, options)
  local reply, code, message = once(printer, { op = "release", id = id }, options)
  if not reply then return nil, code, message end
  return reply.state
end

function print_.cancel(printer, id, options)
  local reply, code, message = once(printer, { op = "cancel", id = id }, options)
  if not reply then return nil, code, message end
  return true
end

return print_
