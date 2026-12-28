package top.militai.gateway;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "gateway.proxy")
public class ProxyProperties {
    private long connectTimeoutMs = 1000;
    private long readTimeoutMs = 3000;
    private int maxRetries = 1;
    private long retryBackoffMs = 100;
    /** Tool id -> full upstream invocation URL. Empty means the tool is not configured for proxying. */
    private Map<String, String> backends = new HashMap<>();

    public long getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(long connectTimeoutMs) {
        this.connectTimeoutMs = Math.max(1, connectTimeoutMs);
    }

    public long getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(long readTimeoutMs) {
        this.readTimeoutMs = Math.max(1, readTimeoutMs);
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = Math.max(0, maxRetries);
    }

    public long getRetryBackoffMs() {
        return retryBackoffMs;
    }

    public void setRetryBackoffMs(long retryBackoffMs) {
        this.retryBackoffMs = Math.max(0, retryBackoffMs);
    }

    public Map<String, String> getBackends() {
        return backends;
    }

    public void setBackends(Map<String, String> backends) {
        this.backends = backends == null ? new HashMap<>() : backends;
    }
}
