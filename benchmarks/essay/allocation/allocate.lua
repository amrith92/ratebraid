-- One immutable allocation per half-open 50-tick interval. Four trusted owners.
-- KEYS[1] is provisioned out-of-band. A missing era is never bootstrapped here.
local h = KEYS[1]
if redis.call('HGET',h,'era') ~= ARGV[1] then return -1 end
local epoch = tonumber(ARGV[2])
if epoch < 0 or epoch > 1000000 or epoch ~= math.floor(epoch) then return -1 end
local old = tonumber(redis.call('HGET',h,'epoch'))
if not old or epoch <= old then return 0 end
local update = {'epoch',epoch}
local rate = {12000,8000,8000}
local shares = {}
for i=1,4 do shares[i] = {} end
for budget=1,3 do
  local weights,total = {},0
  for owner=1,4 do
    local n = tonumber(ARGV[6+4*(budget-1)+owner])
    if not n or n < 0 or n > 1000000 or n ~= math.floor(n) then return -1 end
    weights[owner] = n+1
    total = total+weights[owner]
  end
  local sum = 0
  for owner=1,4 do
    local r = math.floor(rate[budget]*weights[owner]/total)
    sum = sum+r
    shares[owner][budget] = r
  end
  if sum > rate[budget] then return -1 end
end
for i=1,4 do
  if not ARGV[2+i] then return -1 end
  table.insert(update,'owner'..i)
  table.insert(update,ARGV[1]..' '..epoch..' '..ARGV[2+i]..' '..table.concat(shares[i],' '))
end
redis.call('HSET',h,unpack(update))
return 1
