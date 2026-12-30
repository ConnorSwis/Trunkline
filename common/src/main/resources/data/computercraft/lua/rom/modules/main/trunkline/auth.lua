-- Trunkline: challenge-response login helper (docs/protocols/basics.md).
local auth = {}

auth.ITERATIONS = 10000
auth.MAX_ITERATIONS = 200000

local function crypto()
  local api = _G.trunkline
  if not api then error("Trunkline is not available on this computer", 3) end
  return api.crypto
end

--- 32-byte PBKDF2-HMAC-SHA256 verifier. salt is raw bytes.
function auth.verifier(password, salt, iterations)
  if type(iterations) ~= "number" or iterations < 1 or iterations > auth.MAX_ITERATIONS
      or iterations ~= math.floor(iterations) then
    return nil, "invalid", "bad iteration count"
  end
  return crypto().passwordHash(password, salt, iterations)
end

--- proof = HMAC(verifier, "trunkline-auth-v1\n" service server account nonce)
function auth.proof(verifier, service, serverName, account, nonce)
  return crypto().hmacSha256(verifier,
    table.concat({ "trunkline-auth-v1", service, serverName, account, nonce }, "\n"))
end

--- Client side: the proof in hex from what the server sent.
function auth.respond(password, saltHex, iterations, service, serverName, account, nonce)
  local verifier, code, message = auth.verifier(password, crypto().fromHex(saltHex), iterations)
  if not verifier then return nil, code, message end
  return crypto().toHex(auth.proof(verifier, service, serverName, account, nonce))
end

--- What a client sends to register: {iterations, salt = hex, verifier = hex}.
function auth.register(password, iterations)
  iterations = iterations or auth.ITERATIONS
  local salt = crypto().randomBytes(16)
  local verifier, code, message = auth.verifier(password, salt, iterations)
  if not verifier then return nil, code, message end
  return { iterations = iterations, salt = crypto().toHex(salt), verifier = crypto().toHex(verifier) }
end

--- A single-use nonce in hex.
function auth.nonce()
  return crypto().toHex(crypto().randomBytes(16))
end

--- Server side: constant-time check of a hex proof against a stored hex verifier.
function auth.check(verifierHex, service, serverName, account, nonce, proofHex)
  if type(proofHex) ~= "string" or #proofHex ~= 64 or not proofHex:match("^%x+$") then return false end
  local expected = auth.proof(crypto().fromHex(verifierHex), service, serverName, account, nonce)
  return crypto().equals(expected, crypto().fromHex(proofHex))
end

return auth
