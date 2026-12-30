-- Trunkline: small terminal toolkit for 26x20 pocket and 51x19 screens, colour or not.
local ui = {}

function ui.size()
  return term.getSize()
end

--- A colour usable on this terminal: greyscale terminals get black or white.
function ui.colour(colour, background)
  if term.isColour() then return colour end
  if background then
    return (colour == colours.white or colour == colours.lightGrey) and colours.white or colours.black
  end
  return (colour == colours.black) and colours.black or colours.white
end

local function utf8Next(text, i)
  local b = text:byte(i)
  local length, code
  if b < 0x80 then return b, 1
  elseif b >= 0xC2 and b < 0xE0 then length, code = 2, b - 0xC0
  elseif b >= 0xE0 and b < 0xF0 then length, code = 3, b - 0xE0
  elseif b >= 0xF0 and b < 0xF5 then length, code = 4, b - 0xF0
  else return b, 1 end
  for j = 1, length - 1 do
    local c = text:byte(i + j)
    if not c or c < 0x80 or c > 0xBF then return b, 1 end
    code = code * 64 + (c - 0x80)
  end
  return code, length
end

--- UTF-8 to the terminal's one-byte character set, with control characters removed.
function ui.toDisplay(text)
  if not text:find("[^\32-\126]") then return text end
  local out, i = {}, 1
  while i <= #text do
    local code, length = utf8Next(text, i)
    i = i + length
    if code == 9 or code == 10 or code == 13 then
      out[#out + 1] = " "
    elseif code >= 32 and code ~= 127 then
      out[#out + 1] = code < 256 and string.char(code) or "?"
    end
  end
  return table.concat(out)
end

--- Bytes typed at the terminal (Latin-1) back to UTF-8 for the wire.
function ui.fromDisplay(text)
  return (text:gsub("[\128-\255]", function(c)
    local b = c:byte()
    return string.char(0xC0 + math.floor(b / 64), 0x80 + b % 64)
  end))
end

function ui.clip(text, width)
  if #text <= width then return text end
  if width <= 2 then return text:sub(1, width) end
  return text:sub(1, width - 2) .. ".."
end

--- Write a full row (padded and clipped) at line y.
function ui.row(y, text, fg, bg)
  local width = term.getSize()
  term.setCursorPos(1, y)
  term.setTextColour(ui.colour(fg or colours.white))
  term.setBackgroundColour(ui.colour(bg or colours.black, true))
  term.write(ui.clip(text, width) .. (" "):rep(math.max(0, width - #text)))
end

function ui.reset()
  term.setTextColour(colours.white)
  term.setBackgroundColour(colours.black)
end

function ui.clear()
  ui.reset()
  term.clear()
  term.setCursorPos(1, 1)
end

function ui.print(text, colour)
  if colour then term.setTextColour(ui.colour(colour)) end
  print(text)
  if colour then term.setTextColour(colours.white) end
end

--- Split program arguments into positionals and --flags. valued names flags which take a value.
function ui.args(argv, valued)
  valued = valued or {}
  local positional, flags = {}, {}
  local i = 1
  while i <= #argv do
    local arg = argv[i]
    local name = arg:match("^%-%-?([%a][%w%-]*)$")
    if name then
      if name == "h" then name = "help" end
      if valued[name] then
        flags[name] = argv[i + 1] or ""
        i = i + 1
      else
        flags[name] = true
      end
    else
      positional[#positional + 1] = arg
    end
    i = i + 1
  end
  return positional, flags
end

local hints = {
  timeout = "Check the cables and turn on the other computer.",
  refused = "Run 'service status' on the other computer.",
  unreachable = "Run 'ip' to check your settings.",
  no_route = "Run 'route' to check your gateway.",
  no_address = "Run 'ip' to check your address.",
  host_down = "The target computer is off or unloaded.",
  not_found = "Check the spelling.",
  link_down = "Check the cable to your network interface.",
  firewall = "Ask the router owner about its firewall.",
  in_use = "Another program may already be running.",
  limit = "Free some space or close programs.",
  closed = "Connection closed. Try again.",
  reset = "Connection lost. Try again.",
  ttl_expired = "There may be a routing loop.",
  denied = "Check your permissions.",
  untrusted = "Do not type anything there. Run 'diagnose'.",
  expired = "Certificate expired. Tell the site owner.",
  tls_failed = "Check that the site supports HTTPS.",
  insecure = "Tell the site's owner.",
  invalid = "Check what you typed; --help shows how.",
  exists = "Pick another name.",
  full = "Free some disk space.",
  storage_full = "Free some disk space.",
  rate_limited = "Wait a minute and try again.",
  stopped = "Try again when the other side is there.",
}

-- Why this computer is not served, a sentence for each word a router's record can give it.
local WHY = {
  provider = {
    blocked = "Your provider has blocked this line.",
    ended = "The time of your service is over.",
    used_up = "The data of your service is used up.",
    closed = "No service has been bought for this line.",
    waiting = "Your provider has not approved this line yet.",
  },
  router = {
    blocked = "The router has blocked this computer.",
    ended = "This computer's time on the router is over.",
    used_up = "This computer's data on the router is used up.",
    closed = "The router gives this computer no service.",
    waiting = "Waiting for approval on the router.",
  },
}

--- One sentence saying why this computer's line or its router keeps it out, and the state word; nil when
-- nothing is known to.
function ui.why()
  local ran, state = pcall(function() return require("trunkline.line").state() end)
  if ran and state and WHY.provider[state.service] then return WHY.provider[state.service], state.service end
  local asked, interfaces = pcall(function() return _G.trunkline.interfaces() end)
  for _, info in pairs(asked and interfaces or {}) do
    -- A phone or a computer on the access network itself has its provider for a router.
    local from = info.portal and WHY.provider or WHY.router
    if from[info.service] then return from[info.service], info.service end
  end
end

-- A provider which gives this line no service: said so, with its sign-up page when this computer knows it.
local function unserved()
  local ran, state = pcall(function() return require("trunkline.line").state() end)
  state = ran and state or nil
  local portal = state and state.portal
  local asked, interfaces = pcall(function() return _G.trunkline.interfaces() end)
  for _, info in pairs(asked and interfaces or {}) do portal = portal or info.portal end
  local why = ui.why()
  return (why or "This line has no service from its provider.")
    .. (portal and " Sign up at " .. portal .. (state and " or run 'line signin'." or ".") or " Ask the provider.")
end

--- A next step for an error code.
function ui.hint(code)
  if code == "restricted" then return unserved() end
  -- A block is carried out as a firewall rule would be, and says the same word.
  if code == "firewall" then
    local why = ui.why()
    if why then return why end
  end
  return hints[code] or "Run 'ip' and 'netstat -i' to check your network."
end

--- Print a readable error and a next step.
function ui.fail(message, code, hint)
  printError("Error: " .. message .. (code and (" [" .. code .. "]") or ""))
  print("Next: " .. (hint or ui.hint(code)))
end

--- A line of input, offering a default. Returns the trimmed answer in UTF-8.
function ui.ask(question, default)
  local label = question
  if default and default ~= "" then label = label .. " [" .. default .. "]" end
  write(label .. ": ")
  local answer = ui.fromDisplay(read() or ""):match("^%s*(.-)%s*$")
  if answer == "" then return default or "" end
  return answer
end

function ui.confirm(question, default)
  while true do
    local answer = ui.ask(question .. (default and " (Y/n)" or " (y/N)")):lower()
    if answer == "" then return default and true or false end
    if answer == "y" or answer == "yes" then return true end
    if answer == "n" or answer == "no" then return false end
    print("Enter y or n.")
  end
end

--- A numbered choice from a list of labels; returns the index.
function ui.choose(question, options, default)
  print(question)
  for i, option in ipairs(options) do print(" " .. i .. " " .. option) end
  while true do
    local answer = tonumber(ui.ask("Number", tostring(default or 1)))
    if answer and options[answer] then return answer end
    print("Enter a number from 1 to " .. #options .. ".")
  end
end

--- True when the network API is present; otherwise says what to do.
function ui.requireNetwork()
  if _G.trunkline then return true end
  ui.fail("Trunkline networking is not available", nil, "Install the Trunkline mod on the server.")
  return false
end

return ui
