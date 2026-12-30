-- Test-only: a computer of the demonstration town sets itself up. Runs before trunkline.lua, which starts the services.
if _G.trunkline and trunkline.provision() then require("trunkline.demo").run(shell) end
