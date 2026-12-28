-- Atomic Sliding Window Rate Limiter (Redis + Lua)
-- Protects LLM Token budget from burst abuse across User / IP / Endpoint dimensions.
-- KEYS[1] = rate limit ZSet key
-- ARGV[1] = current timestamp (ms)
-- ARGV[2] = window size (ms)
-- ARGV[3] = max allowed requests within window
-- ARGV[4] = unique request member id
local key = KEYS[1]
local now = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])
local member = ARGV[4]

redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
local current = redis.call('ZCARD', key)
if current >= limit then
    return 0
end
redis.call('ZADD', key, now, member)
redis.call('PEXPIRE', key, window)
return 1
