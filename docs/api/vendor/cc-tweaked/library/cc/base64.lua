---@meta

---Functions for converting binary data to and from [base64](https://en.wikipedia.org/wiki/Base64).
local base64 = {}

---Encode a binary string to base64.
---
---To get URL-safe base64, use `"-_"` for `altChars` as recommended by
---[RFC 4648 § 5](https://datatracker.ietf.org/doc/html/rfc4648#section-5) then use
---`textutils.urlEncode` to url encode the result.
---@param str string The binary data to encode.
---@param altChars string? A string of exactly 2 characters used to encode the 62nd and 63rd bit (default = "+/")
---@return string base64 The base64 encoded data
function base64.encode(str, altChars) end

---Decode a base-64 encoded string.
---@param str string The base64-encoded string
---@param altChars string? A string of exactly 2 characters used to encode the 62nd and 63rd bit (default = "+/")
---@return string|nil data The decoded data or nil if not valid base64
---@return string|nil error The reason that the data failed to encode
function base64.decode(str, altChars) end

return base64
