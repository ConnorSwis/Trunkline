-- Trunkline: token-bucket request limits, keyed by client address. Bounded memory.
local limit = {}

local Limit = {}
Limit.__index = Limit

--- Allow `requests` per `per` seconds for each key, with bursts up to `requests`.
function limit.new(requests, per, maxKeys)
  return setmetatable({
    requests = math.max(1, requests), per = math.max(0.05, per), maxKeys = maxKeys or 256,
    buckets = {}, count = 0, clock = os.clock,
  }, Limit)
end

function Limit:_prune(now)
  for key, bucket in pairs(self.buckets) do
    if now - bucket.at >= self.per then
      self.buckets[key] = nil
      self.count = self.count - 1
    end
  end
end

--- true, or false and the number of whole seconds to wait.
function Limit:take(key)
  local now = self.clock()
  local bucket = self.buckets[key]
  if not bucket then
    if self.count >= self.maxKeys then self:_prune(now) end
    -- Still full: every slot is busy, so a newcomer waits rather than evicting a limited client.
    if self.count >= self.maxKeys then return false, math.ceil(self.per) end
    bucket = { tokens = self.requests, at = now }
    self.buckets[key] = bucket
    self.count = self.count + 1
  end
  bucket.tokens = math.min(self.requests, bucket.tokens + (now - bucket.at) * self.requests / self.per)
  bucket.at = now
  if bucket.tokens < 1 then
    return false, math.max(1, math.ceil((1 - bucket.tokens) * self.per / self.requests))
  end
  bucket.tokens = bucket.tokens - 1
  return true
end

return limit
