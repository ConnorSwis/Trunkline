-- Minimal test cases for pure-Lua suites. Each result is reported to the Java harness.
local count = 0

function test(name, body)
  count = count + 1
  local ok, err = pcall(body)
  harness.put(("case%03d"):format(count), name)
  if not ok then harness.put(("fail%03d"):format(count), tostring(err)) end
end

function eq(actual, expected, what)
  if actual ~= expected then
    error((what or "value") .. ": expected " .. textutils.serialise(expected) .. ", got "
      .. textutils.serialise(actual), 2)
  end
end

function truthy(value, what)
  if not value then error((what or "value") .. " is not true", 2) end
  return value
end

-- A folder of examples/ (mounted at /rom/examples) as 'pkg install' would leave it, under the name `as`.
function installExample(folder, as, info)
  local pkg, store = require("trunkline.pkg"), require("trunkline.store")
  local source = "rom/examples/" .. folder
  info = info or assert(store.readTable("/" .. source .. "/package.cfg"))
  local manifest = { name = as or folder, version = info.version, type = info.type, title = info.title,
    command = info.command, role = info.role, desk = info.desk, files = {} }
  local contents = {}
  for i, file in ipairs(pkg.sources(source)) do
    contents[i] = assert(store.read("/" .. file.from))
    manifest.files[i] = { path = file.path, size = #contents[i], sha256 = pkg.hash(contents[i]) }
  end
  manifest = assert(pkg.check(manifest))
  local plan = assert(pkg.plan(manifest, contents))
  assert(pkg.apply("examples.craft", manifest, pkg.hash(folder), plan, function() return false end))
  return manifest
end

-- What the three larger programs of examples/business offer when each is installed by itself.
BUSINESS = {
  bank = { version = "1.0", type = "program", title = "A bank",
    role = { order = 8, label = "A bank", next = { "Put a chest on top (vault) and one behind (counter)." } },
    desk = { id = "bank", title = "Bank", settings = "/etc/bank.cfg" } },
  shop = { version = "1.0", type = "program", title = "A shop",
    role = { order = 9, label = "A shop", next = { "Put a stock chest on top and a pickup chest behind." } },
    desk = { id = "shop", title = "Shop", settings = "/etc/shop.cfg" } },
  isp = { version = "1.0", type = "program", title = "An internet provider",
    role = { order = 10, label = "An internet provider", next = { "Stand this computer next to your router." } },
    desk = { id = "isp", title = "Provider", settings = "/etc/isp.cfg" } },
}
