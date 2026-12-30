online(MAIL_B, GW_EAST)
local store = require("trunkline.store")
if not fs.exists("/etc/maild.cfg") then
  shell.run("maild", "init", "b.craft")
  local config = store.readTable("/etc/maild.cfg")
  config.submitLimit = 4
  store.writeTable("/etc/maild.cfg", config)
  shell.run("maild", "adduser", "bob@b.craft", "bob-secret")
  shell.run("maild", "adduser", "small@b.craft", "small-secret")
  shell.run("maild", "quota", "small@b.craft", "3000")
  shell.run("maild", "adduser", "noisy@b.craft", "noisy-secret")
end
shell.run("maild")
