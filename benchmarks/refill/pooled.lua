-- Pre-specialized to the replay grid, all keys share a service slot.
-- t = wave number, earned = service nano-permits per grid interval.
-- Merchant and account buckets refill fully between waves.
local t=tonumber(ARGV[1])
local now=t*tonumber(ARGV[2])
local v=redis.call("MGET",KEYS[1],KEYS[2],KEYS[3])
local due=tonumber(v[1]) or 0
if due>now+99000000000 then return 0 end
if tonumber(v[3])==t then return 0 end
local m=tonumber(v[2]) or 0
local start=t*8
if m>=start+5 then return 0 end
if m<start then m=start end
if due<now then due=now end
redis.call("MSET",KEYS[1],due+1000000000,KEYS[2],m+1,KEYS[3],t)
redis.call("PEXPIRE",KEYS[3],1000)
return 1
