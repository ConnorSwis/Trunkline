-- b.craft runs its own name server.
online(NAMES_B, GW_EAST)
if not fs.exists("/etc/dnsd.cfg") then
  shell.run("domain", "register", "b.craft")
  shell.run("domain", "ns", "b.craft", "ns.b.craft", NAMES_B)
  local h = fs.open("/etc/dnsd.cfg", "w")
  h.write(textutils.serialise({ recursive = false, zones = { ["b.craft"] = {
    { name = "ns", type = "A", value = NAMES_B },
    { name = "mail", type = "A", value = MAIL_B },
    { name = "@", type = "MX", value = "mail" } } } }))
  h.close()
end
shell.run("dnsd")
