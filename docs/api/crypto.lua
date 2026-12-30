---@meta _
--- Kind: global trunkline.crypto
--- On: computer, turtle, pocket
---
--- Random bytes, hashes, password hashing and Ed25519 signatures.
--- All values are byte strings; `toHex` and `fromHex` change to and from text. A value of the wrong type is a
--- Lua error.

--- The table `trunkline.crypto`.
--- No probe: the global itself.
---@class trunkline.crypto
local crypto = {}

--- Random bytes from the server.
--- Fails: invalid
--- ```lua
--- local door = trunkline.crypto.toHex(trunkline.crypto.randomBytes(4))
--- print("today's door word: " .. door)
--- ```
---@param count integer  At most 4096.
---@return string? bytes
---@return string? code
---@return string? message
function crypto.randomBytes(count) end

--- SHA-256.
--- ```lua
--- print(trunkline.crypto.toHex(trunkline.crypto.sha256("map of the mine, version 3")))
--- ```
---@param data string  Any bytes.
---@return string digest  32 bytes.
function crypto.sha256(data) end

--- HMAC with SHA-256.
--- ```lua
--- local c = trunkline.crypto
--- print(c.toHex(c.hmacSha256("shared-secret", "open gate 2")))
--- ```
---@param key string  Bytes.
---@param data string  Bytes.
---@return string mac  32 bytes.
function crypto.hmacSha256(key, data) end

--- Whether two byte strings are equal, taking the same time whatever they hold.
--- ```lua
--- print(trunkline.crypto.equals("1234", "1234"))
--- ```
---@param a string  Bytes.
---@param b string  Bytes.
---@return boolean equal
function crypto.equals(a, b) end

--- PBKDF2-HMAC-SHA256. A computer has a budget of iterations over time.
--- Fails: invalid, too_large, rate_limited
--- ```lua
--- local c = trunkline.crypto
--- local salt = c.randomBytes(16)
--- local stored = c.passwordHash("swordfish", salt, 10000)
--- print(c.equals(stored, c.passwordHash("swordfish", salt, 10000)))
--- ```
---@param password string  At most 1024 bytes.
---@param salt string  At most 1024 bytes.
---@param iterations integer  1 to 200000.
---@return string? hash  32 bytes.
---@return string? code
---@return string? message
function crypto.passwordHash(password, salt, iterations) end

--- Bytes as lower case hex.
--- ```lua
--- print(trunkline.crypto.toHex("AB"))
--- ```
---@param data string  Bytes.
---@return string hex
function crypto.toHex(data) end

--- Hex back to bytes.
--- Fails: invalid
--- ```lua
--- print(trunkline.crypto.fromHex("4142"))
--- ```
---@param hex string  Hex digits.
---@return string? bytes
---@return string? code
---@return string? message
function crypto.fromHex(hex) end

--- A new Ed25519 key pair.
--- ```lua
--- local c = trunkline.crypto
--- local seed, public = c.ed25519KeyPair()
--- local signature = c.ed25519Sign(seed, "I built the bridge")
--- print(c.ed25519Verify(public, "I built the bridge", signature))
--- ```
---@return string seed  Private, 32 bytes.
---@return string public  32 bytes.
function crypto.ed25519KeyPair() end

--- Signs a message.
--- Fails: invalid
---@param seed string  32 bytes.
---@param message string  Bytes.
---@return string? signature  64 bytes.
---@return string? code
---@return string? message
function crypto.ed25519Sign(seed, message) end

--- Whether a signature fits.
---@param public string  32 bytes.
---@param message string  Bytes.
---@param signature string  64 bytes.
---@return boolean valid
function crypto.ed25519Verify(public, message, signature) end

return crypto
