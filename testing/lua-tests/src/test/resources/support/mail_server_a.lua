-- Serves a.craft and a2.craft; their records are hosted by the registry.
online(MAIL_A, GW_WEST)
local store = require("trunkline.store")
if not fs.exists("/etc/maild.cfg") then
  local function domain(...) shell.run("domain", ...) end
  domain("register", "a.craft")
  domain("set", "a.craft", "mail", "A", MAIL_A)
  domain("set", "a.craft", "@", "MX", "mail")
  domain("register", "a2.craft")
  domain("set", "a2.craft", "@", "MX", "mail.a.craft.")
  domain("register", "down.craft")
  domain("set", "down.craft", "mail", "A", NOBODY)
  domain("set", "down.craft", "@", "MX", "mail")
  shell.run("maild", "init", "a.craft")
  shell.run("maild", "domain", "add", "a2.craft")
  local config = store.readTable("/etc/maild.cfg")
  config.retry, config.expire, config.timeout = { 2, 3 }, 45, 5
  store.writeTable("/etc/maild.cfg", config)
  shell.run("maild", "adduser", "alice@a.craft", "alice-secret")
  shell.run("maild", "adduser", "carol@a2.craft", "carol-secret")
  shell.run("maild", "alias", "add", "postmaster@a.craft", "alice@a.craft")
  shell.run("maild", "alias", "add", "team@a.craft", "alice@a.craft", "carol@a2.craft")
end
shell.run("maild")
