-- Startup program which scripts/server-test puts on a demonstration computer. It runs the numbered steps the
-- driver writes into /remote/, one at a time, and leaves each result beside it.
_G.shell, _G.require = shell, require
dofile("/remote/drive.lua")

local done = 0
while fs.exists("/remote/" .. (done + 1) .. ".out") do done = done + 1 end

while true do
  local path = "/remote/" .. (done + 1) .. ".lua"
  if fs.exists(path) then
    local file = fs.open(path, "r")
    local code = file.readAll()
    file.close()
    local chunk, problem = load(code, "=step", "t", _ENV)
    local ok, value = false, problem
    if chunk then ok, value = pcall(chunk) end
    file = fs.open("/remote/" .. (done + 1) .. ".tmp", "w")
    file.write(textutils.serialiseJSON({ ok = ok, value = tostring(value) }))
    file.close()
    fs.move("/remote/" .. (done + 1) .. ".tmp", "/remote/" .. (done + 1) .. ".out")
    done = done + 1
  end
  sleep(0.25)
end
