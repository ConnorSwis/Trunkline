---@meta trunkline.auth
--- On: computer, turtle
---
--- Login by challenge: the server stores a verifier, never the password, and a client proves it knows the
--- password by signing the server's nonce. Needs the `trunkline` global; an error without it.

--- Verifiers, proofs and nonces.
--- ```lua
--- local auth = require("trunkline.auth")
--- local record = assert(auth.register("hunter22", 1000))
--- local nonce = auth.nonce()
--- local proof = auth.respond("hunter22", record.salt, record.iterations, "arcade", "games.mc", "ann", nonce)
--- print(auth.check(record.verifier, "arcade", "games.mc", "ann", nonce, proof))
--- ```
---@class trunkline.auth
---@field ITERATIONS integer  Default PBKDF2 iterations, 10000.
---@field MAX_ITERATIONS integer  200000.
local auth = {}

--- The 32 byte PBKDF2-HMAC-SHA256 verifier of a password.
--- Fails: invalid
---@async
---@param password string
---@param salt string  Raw bytes.
---@param iterations integer  1 to 200000.
---@return string? verifier  Raw bytes.
---@return string? code
---@return string? message
function auth.verifier(password, salt, iterations) end

--- HMAC of the verifier over "trunkline-auth-v1", service, server, account and nonce, one a line.
---@param verifier string  Raw bytes.
---@param service string
---@param serverName string
---@param account string
---@param nonce string
---@return string proof  Raw bytes.
function auth.proof(verifier, service, serverName, account, nonce) end

--- The client's side: the proof in hex, from what the server sent.
--- Fails: invalid
---@async
---@param password string
---@param saltHex string
---@param iterations integer
---@param service string
---@param serverName string
---@param account string
---@param nonce string
---@return string? proofHex
---@return string? code
---@return string? message
function auth.respond(password, saltHex, iterations, service, serverName, account, nonce) end

--- What a client sends to register, with a new random salt.
--- Fails: invalid
---@async
---@param password string
---@param iterations? integer  Default 10000.
---@return trunkline.auth.Record? record
---@return string? code
---@return string? message
function auth.register(password, iterations) end

--- A new random nonce of 32 hex digits, to be used once.
---@return string nonce
function auth.nonce() end

--- The server's side: whether the proof matches the stored verifier. Constant-time.
---@param verifierHex string
---@param service string
---@param serverName string
---@param account string
---@param nonce string
---@param proofHex any  Anything but 64 hex digits gives false.
---@return boolean ok
function auth.check(verifierHex, service, serverName, account, nonce, proofHex) end

--- What a server stores for one account.
--- Example: { iterations = 1000, salt = "1db85b8ef318d89530316dfa811b139e", verifier = "1c87b0e0f233eb23db6019eef3a09ed0d8f1655f541312806b02853b73921d6c" }
---@class trunkline.auth.Record
---@field iterations integer
---@field salt string  32 hex digits.
---@field verifier string  64 hex digits.
---@field [string] any  What the program keeps with it.

return auth
