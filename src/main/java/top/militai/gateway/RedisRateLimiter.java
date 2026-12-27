package top.militai.gateway;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

public class RedisRateLimiter implements RateLimiter {
    private final StringRedisTemplate redis;
    private final int limit;
    private final long windowSeconds;

    public RedisRateLimiter(StringRedisTemplate redis, int limit, long windowSeconds) {
        this.redis = redis;
        this.limit = Math.max(1, limit);
        this.windowSeconds = Math.max(1, windowSeconds);
    }

    @Override
    public boolean allow(String key) {
        String redisKey = "militai:rate:" + key;
        try {
            Long count = redis.opsForValue().increment(redisKey);
            if (count != null && count == 1L) {
                redis.expire(redisKey, Duration.ofSeconds(windowSeconds));
            }
            return count == null || count <= limit;
        } catch (Exception ex) {
            // Redis 不可用时降级为允许，避免网关整体不可用；生产环境应配合监控告警。
            return true;
        }
    }
}
