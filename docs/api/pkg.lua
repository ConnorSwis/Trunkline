---@meta trunkline.pkg
--- On: computer, turtle
---
--- Share programs, site templates and themes between computers. A publisher keeps packages in `<site>/.pkg`, which
--- `webd` serves over https with a statement signed by the site; an installer checks that statement and the hash
--- of every file. The program `pkg` does this from the shell: `list`, `install host/name`, `update`, `info`,
--- `remove`, `publish`, `unpublish`, `published`. Installed programs go to `/pkg/<name>` with a starter in
--- `/pkg/bin`, templates to `/pkg/templates/<name>`, themes to `/pkg/themes/<name>`. A package's program can do
--- everything the computer can.
---
--- A folder to publish has a `package.cfg` (see `trunkline.pkg.PackageCfg`), which `pkg publish` writes after
--- asking; hidden files and `package.cfg` itself are not published.

--- The pkg module.
--- ```lua
--- local pkg = require("trunkline.pkg")
--- local f = fs.open("/tool/sorter.lua", "w")
--- f.write("print('sorting')")
--- f.close()
--- local m = assert(pkg.publish("/www", "/tool", { name = "sorter", version = "1.0" }))
--- print(m.name, #m.files)
--- ```
---@class trunkline.pkg
---@field FOLDER string  `.pkg`.
---@field PREFIX string  Web path, `/.trunkline/pkg/`.
---@field RECORD string  What is installed, `/etc/pkg.cfg`.
---@field MAX_FILES integer  Files in a package, 32.
---@field MAX_FILE integer  Bytes of a file, 65536.
---@field MAX_TOTAL integer  Bytes of a package, 262144.
---@field MAX_MANIFEST integer  Bytes of a manifest, 16384.
---@field MAX_PACKAGES integer  Packages of one site, 32.
---@field TYPES table<string, boolean>  `program`, `template`, `theme`.
local pkg = {}

--- SHA-256 in hex.
---@param data string
---@return string hex
function pkg.hash(data) end

--- At most 32 small letters, digits and `-`; not `bin`, `index`, `templates`, `themes`.
---@param name any
---@return boolean valid
function pkg.validName(name) end

--- Starts with a digit, at most 16 letters, digits, `.`, `-`.
---@param version any
---@return boolean valid
function pkg.validVersion(version) end

--- A relative file name of at most 4 parts which cannot leave its folder or name a hidden file.
---@param path any
---@return boolean valid
function pkg.validPath(path) end

--- -1, 0 or 1; the numbers between dots are compared one by one.
---@param a string
---@param b string
---@return integer order
function pkg.compare(a, b) end

--- A manifest checked field by field, with only the known fields.
--- Fails: invalid
---@param manifest table
---@return trunkline.pkg.Manifest? manifest
---@return string? code
---@return string? message
function pkg.check(manifest) end

--- The files of a folder (or one file), sorted.
---@param source string
---@return trunkline.pkg.Source[] files
function pkg.sources(source) end

--- Puts a package into `<root>/.pkg/<name>`. The same version with other files is refused.
--- Fails: not_found, invalid, exists, limit
---@param root string  Folder of the site.
---@param source string  Folder or program file.
---@param info trunkline.pkg.PackageCfg
---@return trunkline.pkg.Manifest? manifest
---@return string? code
---@return string? message
function pkg.publish(root, source, info) end

--- Removes a published package.
--- Fails: invalid, not_found
---@param root string
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function pkg.unpublish(root, name) end

--- The manifest of a published package and its exact bytes.
--- Fails: invalid, not_found
---@param root string
---@param name string
---@return trunkline.pkg.Manifest? manifest
---@return string? data  Or the code.
---@return string? message
function pkg.published(root, name) end

--- What a site has published.
---@param root string
---@return trunkline.pkg.Listing[] packages
function pkg.list(root) end

--- What `webd` answers under `PREFIX`.
---@param root string
---@param request table  A web request.
---@param certName? string  Certificate which signs. Without it `signed` answers 503.
---@return table response  `{status, headers, body}`.
function pkg.serve(root, request, certName) end

--- `host/name` in two parts.
--- Fails: invalid
---@param spec string  Such as `tools.mc/sorter`.
---@return string? host
---@return string name  Or the code.
---@return string? message
function pkg.address(spec) end

--- The packages a host offers.
--- Fails: not_found, invalid, unreachable, timeout, refused, untrusted
---@async
---@param host string
---@return trunkline.pkg.Listing[]? packages
---@return string? code
---@return string? message
function pkg.browse(host) end

--- The checked manifest of `host/name`, proved to come from the owner of the host. The second value is its hash.
--- Fails: not_found, invalid, untrusted, unreachable, timeout, refused
---@async
---@param host string
---@param name string
---@return trunkline.pkg.Manifest? manifest
---@return string? hash  Or the code.
---@return string? message
function pkg.fetch(host, name) end

--- Every file of a manifest; one wrong byte refuses all.
--- Fails: not_found, untrusted, unreachable, timeout, refused
---@async
---@param host string
---@param manifest trunkline.pkg.Manifest
---@return string[]? contents
---@return string? code
---@return string? message
function pkg.download(host, manifest) end

--- What is installed.
--- Fails: invalid
---@return trunkline.pkg.Record? record
---@return string? code
---@return string? message
function pkg.record() end

--- Where a package is installed.
---@param manifest trunkline.pkg.Manifest  Only `name` and `type` are read.
---@return string folder
function pkg.folder(manifest) end

--- What installing would do, file by file. The second value is the installed entry, if any.
--- Fails: invalid
---@param manifest trunkline.pkg.Manifest
---@param contents string[]  In the order of the manifest's files.
---@return trunkline.pkg.PlanEntry[]? plan
---@return table? old  Or the code.
---@return string? message
function pkg.plan(manifest, contents) end

--- Writes a plan. Returns the changed files which were kept (the new ones are beside them as `.new`).
--- Fails: invalid, exists, limit
---@param host string
---@param manifest trunkline.pkg.Manifest
---@param hash string
---@param plan trunkline.pkg.PlanEntry[]
---@param keep fun(entry: trunkline.pkg.PlanEntry): boolean  Asked for each changed file.
---@return string[]? kept
---@return string? code
---@return string? message
function pkg.apply(host, manifest, hash, plan, keep) end

--- Files of an installed package which are no longer as installed.
--- Fails: not_found
---@param name string
---@return string[]? paths
---@return table|string entry  Or the code.
---@return string? message
function pkg.changed(name) end

--- Deletes what was installed, leaving changed files, which are returned.
--- Fails: invalid, not_found, limit
---@param name string
---@return string[]? kept
---@return string? code
---@return string? message
function pkg.remove(name) end

--- How many of the files are `.lua` or `.lhtml`.
---@param files trunkline.pkg.FileInfo[]
---@return integer count
function pkg.codeFiles(files) end

--- The `package.cfg` of a folder, a Lua table. `name` and `version` are needed to publish.
--- Example: { name = "sorter", version = "1.0", type = "program", title = "Sorting hall" }
---@class trunkline.pkg.PackageCfg
---@field name string  See `validName`.
---@field version string  See `validVersion`.
---@field type? "program"|"template"|"theme"  Default `program`.
---@field title? string  At most 60 characters. Default "".
---@field about? string  At most 200. Default "".
---@field author? string  At most 60. Default "".
---@field command? string  Program only: the file `<command>.lua` is what runs. Default: the name.
---@field role? trunkline.pkg.Role  Program only: a `netsetup` choice. Default: none.
---@field desk? trunkline.pkg.Desk  Program only: a desk section. Default: none.

--- A `netsetup` choice of a package.
--- Example: { order = 8, label = "A sorting hall", service = true, port = 80, settings = "/etc/sorter.cfg", init = true, next = { "Put a chest on top." } }
---@class trunkline.pkg.Role
---@field order integer  1 to 999.
---@field label string  At most 40 characters.
---@field service? boolean  Run as a background service. Default false.
---@field port? integer  Default: none.
---@field settings? string  A file `/etc/<name>.cfg`. Default: none.
---@field init? boolean  Make the settings file. Default false.
---@field next? string[]  Up to 4 lines of advice. Default: none.

--- A desk section of a package.
--- Example: { id = "sorter", title = "Sorter", settings = "/etc/sorter.cfg" }
---@class trunkline.pkg.Desk
---@field id string
---@field title string  At most 24 characters.
---@field settings string  The file which shows the program is set up.

--- A package's manifest.
--- Example: { name = "farm", version = "1.0", type = "program", title = "Farm helper", about = "", author = "", files = { { path = "farm.lua", size = 13, sha256 = "2fd4e37b085b186c81dca802cb0adde0269d6a2a1ac31dcf7fa511569a785a63" } } }
---@class trunkline.pkg.Manifest
---@field name string
---@field version string
---@field type "program"|"template"|"theme"
---@field title string
---@field about string
---@field author string
---@field files trunkline.pkg.FileInfo[]
---@field command? string  Missing when not named.
---@field role? trunkline.pkg.Role  Missing without one.
---@field desk? trunkline.pkg.Desk  Missing without one.

--- One file of a manifest.
--- Example: { path = "farm.lua", size = 13, sha256 = "2fd4e37b085b186c81dca802cb0adde0269d6a2a1ac31dcf7fa511569a785a63" }
---@class trunkline.pkg.FileInfo
---@field path string
---@field size integer  Bytes.
---@field sha256 string

--- A file found by `sources`.
--- Example: { path = "farm.lua", from = "src/farm.lua" }
---@class trunkline.pkg.Source
---@field path string  Within the package.
---@field from string  Where it lies.

--- A package as listed.
--- Example: { name = "farm", version = "1.0", type = "program", title = "Farm helper", author = "" }
---@class trunkline.pkg.Listing
---@field name string
---@field version string
---@field type string
---@field title string
---@field author string

--- One file of a plan.
--- Example: { path = "farm.lua", dest = "/pkg/farm/farm.lua", data = "print('farm')", state = "new" }
---@class trunkline.pkg.PlanEntry
---@field path string  `bin` for the starter.
---@field dest string
---@field data string
---@field state "new"|"same"|"update"|"conflict"  `conflict`: changed here since it was installed.

--- The installed packages, by name (`/etc/pkg.cfg`).
--- Example: { installed = { farm = { from = "base.mc", version = "1.0", type = "program", author = "", title = "Farm helper", manifest = "2fd4e37b085b186c", files = { { path = "farm.lua", dest = "/pkg/farm/farm.lua", sha256 = "2fd4e37b085b186c" } } } } }
---@class trunkline.pkg.Record
---@field installed table<string, trunkline.pkg.Installed>
---@field published? table<string, table>  Answers of `pkg publish` for single files. Missing until then.

--- One installed package.
--- Example: { from = "base.mc", version = "1.0", type = "program", author = "", title = "Farm helper", manifest = "2fd4e37b085b186c", files = { { path = "farm.lua", dest = "/pkg/farm/farm.lua", sha256 = "2fd4e37b085b186c" } } }
---@class trunkline.pkg.Installed
---@field from string  Host.
---@field version string
---@field type string
---@field author string
---@field title string
---@field manifest string  Hash of the manifest.
---@field files trunkline.pkg.InstalledFile[]
---@field command? string  Missing when not named.
---@field role? trunkline.pkg.Role  Missing without one.
---@field desk? trunkline.pkg.Desk  Missing without one.
---@field cfg? string  Hash of the written `package.cfg`. Missing when it was not written.

--- An installed file.
--- Example: { path = "farm.lua", dest = "/pkg/farm/farm.lua", sha256 = "2fd4e37b085b186c" }
---@class trunkline.pkg.InstalledFile
---@field path string
---@field dest string
---@field sha256 string

return pkg
