-- mail: the mail account this computer sends from (trunkline.verify sends its codes with it).
local ui = require("trunkline.ui")
local mail = require("trunkline.mail")

local argv, flags = ui.args({ ... }, { server = true })
local command = argv[1]

local function usage()
  print("Usage:")
  print(" mail login [address]")
  print("   [--server <host>]")
  print(" mail status")
  print(" mail forget")
  print("The account which sends")
  print("this computer's codes.")
end

if flags.help or (command ~= "login" and command ~= "status" and command ~= "forget") then
  if command and not flags.help then ui.fail("no command " .. command, "invalid", "Use login, status or forget.")
  else usage() end
  return
end

if command == "forget" then
  mail.forgetAccount()
  print("Forgotten.")
  return
end

local saved = mail.loadAccount()
if command == "status" then
  if saved and saved.login then
    ui.print("Sends as " .. saved.address)
    if saved.server then ui.print("Server " .. saved.server) end
  else
    print("No account. Run")
    print("'mail login'.")
  end
  return
end

if not ui.requireNetwork() then return end
local address = argv[2]
if not address then
  write("Address: ")
  address = read(nil, nil, nil, saved and saved.address)
end
local full = mail.parseAddress(address)
if not full then
  ui.fail(address .. " is not an address", "invalid", "Use name@domain.craft")
  return
end
write("Password: ")
local password = ui.fromDisplay(read("*"))

local session, code, message = mail.open(full, { server = flags.server })
if not session then
  ui.fail(tostring(message), code, "Run 'diagnose' with the mail server's name.")
  return
end
local login
login, code, message = session:login(password)
session:close()
if not login then
  ui.fail(tostring(message), code, "Check the address and the password.")
  return
end
-- The login is what the server's challenge needs, not the password.
if not mail.saveAccount({ address = full, server = flags.server, login = login }) then
  ui.fail("cannot save the login", "full", "Free some disk space.")
  return
end
print("Logged in.")
