package top.militai.gateway;

public interface RateLimiter {
    boolean allow(String key);
}
