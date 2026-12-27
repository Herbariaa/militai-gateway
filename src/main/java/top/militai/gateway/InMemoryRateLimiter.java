package top.militai.gateway;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public class InMemoryRateLimiter implements RateLimiter {
    private record Window(long startMs, AtomicInteger count) {
    }

    private final int limit;
    private final long windowMs;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public InMemoryRateLimiter(int limit, long windowSeconds) {
        this.limit = Math.max(1, limit);
        this.windowMs = Math.max(1, windowSeconds) * 1000L;
    }

    @Override
    public boolean allow(String key) {
        long now = System.currentTimeMillis();
        Window window = windows.compute(key, (k, current) -> {
            if (current == null || now - current.startMs() >= windowMs) {
                return new Window(now, new AtomicInteger(1));
            }
            current.count().incrementAndGet();
            return current;
        });
        return window.count().get() <= limit;
    }
}
