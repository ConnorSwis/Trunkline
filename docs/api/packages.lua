---@meta trunkline.packages
--- On: computer, turtle
---
--- What installed packages add: manifests of data packs (`/rom/trunkline/packages/<id>.lua`) and what
--- `pkg install` recorded in `/etc/pkg.cfg`. Listing runs no package program. A broken manifest or entry is
--- skipped.

--- Read what is installed.
--- ```lua
--- local packages = require("trunkline.packages")
--- print(packages.installed("weather"), #packages.list())
--- local role = packages.packageRole({ order = 50, label = "Weather station", service = true })
--- print(role.label)
--- ```
---@class trunkline.packages
---@field RECORD string  "/etc/pkg.cfg".
---@field DIR string  "/rom/trunkline/packages".
---@field MAX_MANIFESTS integer  16.
---@field MAX_BYTES integer  Bytes of a manifest, 8192.
---@field MAX_ROLES integer  32.
---@field MAX_TEMPLATES integer  32.
---@field MAX_SECTIONS integer  16.
---@field MAX_PROGRAMS integer  32.
local packages = {}

--- Checks the `netsetup` choice a package names for its own program. Nil for anything else.
---@param entry any  `order` (1 to 999) and `label` (to 40 characters) are needed.
---@return trunkline.packages.PackageRole? role
function packages.packageRole(entry) end

--- Checks the desk section a package names for its own program. Nil for anything else.
---@param entry any  `id`, `title` (to 24 characters) and `settings` (a file under /etc ending .cfg).
---@return trunkline.packages.Desk? section
function packages.packageDesk(entry) end

--- The manifests, then the packages `pkg install` recorded.
---@return trunkline.packages.Info[] list
function packages.list() end

--- Whether one is installed.
---@param id string
---@return boolean installed
function packages.installed(id) end

--- The `netsetup` choice of a package installed with `pkg`, or nil.
---@param id string
---@return trunkline.packages.Role? role
function packages.role(id) end

--- The `netsetup` choices of all packages, by order.
---@return trunkline.packages.Role[] roles
function packages.roles() end

--- Site templates.
---@return trunkline.packages.Template[] templates
function packages.templates() end

--- The names of all desk sections.
---@return string[] names
function packages.deskSections() end

--- The desk sections of packages installed with `pkg`.
---@return trunkline.packages.Desk[] sections
function packages.desks() end

--- The programs listed by `trunkline`: each is `{ name, text }` by position.
---@return string[][] programs
function packages.programs() end

--- A checked choice of an installed package.
--- Example: { order = 50, label = "Weather", service = true, port = 80, init = false, next = {} }
---@class trunkline.packages.PackageRole
---@field order integer
---@field label string
---@field service boolean  The program runs as a service.
---@field port? integer  Missing when it names none.
---@field settings? string  A file under /etc. Missing when it names none.
---@field init boolean  Run the program's `init` first.
---@field next string[]  Up to 4 lines of what to do next.

--- A choice of `netsetup`.
--- No example: none is installed in the test run.
---@class trunkline.packages.Role
---@field order integer
---@field label string
---@field program? string  A service to enable. Missing when `start` is given.
---@field start? string  A program which asks its own questions. Missing when `program` is given.
---@field name? string  Name of the `start` program. Missing with `program`.
---@field port? integer  Missing when it names none.
---@field settings? string  Missing when it names none.
---@field init? boolean  Missing with `start`.
---@field next string[]

--- A desk section of a package.
--- Example: { id = "weather", title = "Weather", settings = "/etc/weather.cfg" }
---@class trunkline.packages.Desk
---@field id string
---@field title string
---@field settings string  The file which shows the program is set up here.

--- One package.
--- No example: none is installed in the test run.
---@class trunkline.packages.Info
---@field id string
---@field version string  "?" when it gives none.
---@field api integer  1.

--- One site template.
--- No example: none is installed in the test run.
---@class trunkline.packages.Template
---@field name string
---@field text string

return packages
