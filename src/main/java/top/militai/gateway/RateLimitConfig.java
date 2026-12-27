package top.militai.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class RateLimitConfig {
    @Bean
    @ConditionalOnProperty(name = "gateway.rate-limit.backend", havingValue = "redis")
    public RateLimiter redisRateLimiter(
            StringRedisTemplate redis,
            @Value("${gateway.rate-limit.limit:60}") int limit,
            @Value("${gateway.rate-limit.window-seconds:60}") long windowSeconds) {
        return new RedisRateLimiter(redis, limit, windowSeconds);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.rate-limit.backend", havingValue = "memory", matchIfMissing = true)
    public RateLimiter inMemoryRateLimiter(
            @Value("${gateway.rate-limit.limit:60}") int limit,
            @Value("${gateway.rate-limit.window-seconds:60}") long windowSeconds) {
        return new InMemoryRateLimiter(limit, windowSeconds);
    }
}
