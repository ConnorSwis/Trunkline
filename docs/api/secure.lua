---@meta trunkline.secure
--- On: computer, turtle
---
--- Secure connections, site certificates and signed statements.
--- A certificate is signed with a domain's owner key; a visitor checks it against the key the registry holds.
--- Certificates are kept in `/.trunkline/certs`. Other codes: `untrusted`, `expired`, `tls_failed`.

--- Certificates, secure client and server connections, and statements which anyone can check.
---@class trunkline.secure
---@field PORT integer  443.
---@field CERT_DIR string  Where certificates are kept.
---@field KEY_TTL integer  Seconds an owner key is remembered, 300.
---@field MAX_CERTIFICATES integer  One server can choose among 32.
---@field MAX_DELEGATIONS integer  Names signed for elsewhere, 32.
---@field DELEGATIONS string  "/etc/certsign.cfg".
---@field RETRY integer  Seconds before a failed signature is tried again, 3600.
local secure = {}

--- The domain whose key speaks for a host: its last two labels.
--- Fails: invalid
--- ```lua
--- print(require("trunkline.secure").domainOf("www.shop.craft"))
--- ```
---@param host string
---@return string? domain
---@return string? code
---@return string? message
function secure.domainOf(host) end

--- The owner key of a host's domain, from the registry, kept five minutes. The second value is true when it
--- was remembered.
--- Fails: invalid, not_found, timeout, unreachable
---@async
---@param host string
---@param options? trunkline.secure.OwnerKeyOptions  Default: none set.
---@return string? key  32 bytes.
---@return boolean|string cached  On failure the code.
---@return string? message
function secure.ownerKey(host, options) end

--- Forgets remembered owner keys.
function secure.flush() end

--- Where a host's certificate is stored. `*` is written `_`.
--- ```lua
--- print(require("trunkline.secure").certPath("*.base.mc"))
--- ```
---@param host string
---@return string path
function secure.certPath(host) end

--- The stored certificate of a host, or the wildcard one covering it.
--- Fails: invalid, not_found
--- ```lua
--- local cert, code = require("trunkline.secure").loadCert("nobody.craft")
--- print(cert and cert.host or code)
--- ```
---@param host string|nil
---@return trunkline.secure.Certificate? certificate
---@return string? code
---@return string? message
function secure.loadCert(host) end

--- Writes a certificate, also to a disk.
---@param cert trunkline.secure.Certificate
---@param path? string  Default: `certPath(cert.host)`.
---@return true? ok
---@return string? code
---@return string? message
function secure.saveCert(cert, path) end

--- A new site key and certificate, signed with the domain key on this computer, and saved.
--- Fails: invalid, not_found
--- ```lua
--- require("trunkline.registry").createKey("library.craft")
--- local cert = assert(require("trunkline.secure").newCert("www.library.craft", 7))
--- print(cert.host)
--- ```
---@param host string|nil  A host of a domain whose key is here, or `*.host`.
---@param days? number  At most 30. Default 30.
---@return trunkline.secure.Certificate? certificate
---@return string? code
---@return string? message
function secure.newCert(host, days) end

--- Stores a certificate from a file, such as one carried on a disk.
--- Fails: invalid
---@param path string
---@return trunkline.secure.Certificate? certificate
---@return string? code
---@return string? message
function secure.addCert(path) end

--- Every stored certificate, by host.
--- ```lua
--- for _, cert in ipairs(require("trunkline.secure").list()) do
---   print(cert.host, cert.expires)
--- end
--- ```
---@return trunkline.secure.Certificate[] certificates
function secure.list() end

--- Makes (once) a site key here for a name whose domain key is elsewhere, and returns its public half.
--- Fails: invalid
--- ```lua
--- print(require("trunkline.secure").request("shop.market.craft"))
--- ```
---@param host string|nil
---@param tag? string  Keeps several keys for one name apart; small letters, digits and -. Default none.
---@return string? publicHex
---@return string? code
---@return string? message
function secure.request(host, tag) end

--- Signs a certificate for a site key held elsewhere. The domain key does not leave this computer.
--- Fails: invalid, not_found
--- ```lua
--- local secure = require("trunkline.secure")
--- require("trunkline.registry").createKey("market.craft")
--- local public = secure.request("stall.market.craft")
--- local certificate, expires = secure.signFor("stall.market.craft", public, 30)
--- print(#certificate, expires)
--- ```
---@param host string
---@param pubHex string  64 hex digits.
---@param days? number  1 to 30. Default 30.
---@return string? certificateHex
---@return number|string expires  Milliseconds since 1970; on failure the code.
---@return string? message
function secure.signFor(host, pubHex, days) end

--- Stores a certificate signed for a key made with `request`, after checking it.
--- Fails: invalid, not_found, timeout
---@async
---@param host string
---@param certHex string
---@param tag? string  The tag used with `request`. Default none.
---@return trunkline.secure.Certificate? certificate
---@return string? code
---@return string? message
function secure.installCert(host, certHex, tag) end

--- Forgets the certificate of a name.
--- Fails: invalid
---@param host string
---@param tag? string  Also deletes the key made with this tag. Default none.
---@return true? ok
---@return string? code
---@return string? message
function secure.removeCert(host, tag) end

--- The names this computer signs certificates for.
---@return trunkline.secure.Delegation[] entries
function secure.delegations() end

--- Remembers to keep a certificate for another computer renewed.
--- Fails: limit
---@param entry trunkline.secure.Delegation
---@return true? ok
---@return string? code
---@return string? message
function secure.delegate(entry) end

--- Stops renewing a name.
--- Fails: not_found
---@param host string
---@param provider? string  Without it, at every provider.
---@return true? ok
---@return string? code
---@return string? message
function secure.undelegate(host, provider) end

--- Signs for one delegation and posts it to `https://www.<provider>/domain-cert`.
--- Fails: invalid, not_found, denied, timeout, unreachable
---@async
---@param entry trunkline.secure.Delegation  `expires` and `life` are set.
---@param post? function  Sends the request. Default `http.request` of `trunkline.http`.
---@return true? ok
---@return string? code
---@return string? message
function secure.sendCert(entry, post) end

--- Makes new certificates for those with less than a third of their life left, and renews delegations.
---@async
---@return trunkline.secure.RenewResult[] results
---@return number seconds  After which to look again.
function secure.autoRenew() end

--- A secure connection by host name. It succeeds only if the server proves it holds a certificate of the owner.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed, limit, no_address, no_route, untrusted, expired, tls_failed
--- ```lua norun: needs a registry and a secure server
--- local conn, code, message = require("trunkline.secure").connect("bank.craft", 443, 5)
--- if conn then conn:send("hello\n") conn:close() else print(message) end
--- ```
---@async
---@param host string  A registered host name, not an address.
---@param port? integer  Default 443.
---@param timeout? number  Seconds. Default 10.
---@return trunkline.secure.Conn? conn
---@return string? code
---@return string? message
function secure.connect(host, port, timeout) end

--- Makes an accepted connection secure, before anything was read from it.
--- Fails: invalid, limit, timeout, closed
---@async
---@param conn trunkline.net.Conn
---@param cert trunkline.secure.Certificate|trunkline.secure.Certificate[]  A list is chosen from by name.
---@param timeout? number  Seconds. Default 10.
---@return trunkline.secure.Conn? conn
---@return string? code
---@return string? message
function secure.wrapServer(conn, cert, timeout) end

--- A token which says: the holder of this certificate states `payload`, for this purpose, for this long.
--- Fails: invalid, too_large
--- ```lua
--- local secure = require("trunkline.secure")
--- require("trunkline.registry").createKey("guild.craft")
--- local cert = secure.newCert("guild.craft")
--- local token = assert(secure.sign(cert, "pass", { member = "Ann" }, 3600))
--- print(#token)
--- ```
---@param cert trunkline.secure.Certificate|nil
---@param purpose string  Checked by the reader.
---@param payload table  JSON values. A wildcard certificate needs `payload.iss`.
---@param seconds? number  How long it holds. Without it, no expiry.
---@return string? token
---@return string? code
---@return string? message
function secure.sign(cert, purpose, payload, seconds) end

--- Payload and issuer of a token, after checking it against the issuer's owner key.
--- Fails: invalid, not_found, timeout, unreachable
---@async
---@param token string
---@param purpose string
---@return table? payload
---@return string issuerOrCode
---@return string? message
function secure.verifySigned(token, purpose) end

--- For `ownerKey`.
---@class trunkline.secure.OwnerKeyOptions
---@field fresh? boolean  Ask the registry again. Default false.
---@field timeout? number  Seconds. Default 10.

--- A stored certificate with its site key.
--- No example: it holds raw bytes of a certificate and a private key.
---@class trunkline.secure.Certificate
---@field cert string  Certificate bytes.
---@field key string  Site key seed, 32 bytes.
---@field host string
---@field expires number  Milliseconds since 1970.
---@field life? number  Milliseconds it was made for. Missing in a file without it.

--- A secure stream: a `trunkline.net.Conn` with two more fields.
--- No example: it is a live connection.
---@class trunkline.secure.Conn : trunkline.net.Conn
---@field secure true
---@field host string  The name proved, or the server's own.
---@field serverName? string  The name the client asked for, on the server side. Missing on a client connection.

--- A name signed for another computer.
--- Example: { host = "shop.farm.craft", tenant = "farm", provider = "arcade.craft", pub = "98c758220bf5ecdbfe32ee5756a24ed9764ea4f7fafb9448e067766f1c57857a", expires = 1798342934192, life = 2592000000 }
---@class trunkline.secure.Delegation
---@field host string
---@field provider string  Domain of the host's provider.
---@field tenant string  Who it is for at the provider.
---@field pub string  Site public key, hex.
---@field expires? number  Milliseconds since 1970. Missing before the first signature.
---@field life? number  Milliseconds. Missing before the first signature.
---@field tried? number  When the last renewal was tried. Missing until then.

--- One certificate of `autoRenew`.
--- Example: { host = "shop.farm.craft", renewed = false, code = "not_found" }
---@class trunkline.secure.RenewResult
---@field host string
---@field renewed boolean
---@field code? string  Missing when it went well.

return secure
