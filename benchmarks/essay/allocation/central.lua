-- One hash. 8-byte binary account fields have a disjoint namespace.
-- Trusted driver supplies ordered logical ticks (10 ms), canonical account,
-- canonical tenant and warehouse. All arithmetic is integral below 2^53.
local h = KEYS[1]
local t = tonumber(ARGV[1])
local k = ARGV[2]
local tenant = 'T'..ARGV[3]
local warehouse = 'W'..ARGV[4]
local f = redis.call('HMGET',h,'era',k,'S',tenant,warehouse)
if f[1] ~= ARGV[5] or t<0 or t>50000000 or t~=math.floor(t) or #k~=8 then return -1 end
if f[2] and tonumber(f[2]) > t then return 0 end
local base = 1000000
local function ready(value,rate,cap)
  if not value then return cap end
  local n = tonumber(value)
  local elapsed = t-math.floor(n/base)
  if elapsed < 0 then return -1 end
  return math.min(cap, n%base+elapsed*rate)
end
local s = ready(f[3],12000,60000)
local a = ready(f[4],10000,50000)
local w = ready(f[5],8000,40000)
if math.min(s,a,w)<100 then return 0 end
-- All checks precede the only mutating command.
local origin = t*base-100
redis.call('HSET',h,k,t+tonumber(ARGV[6]),'S',origin+s,tenant,origin+a,warehouse,origin+w)
return 1
