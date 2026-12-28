package top.militai.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class ToolProxyService {
    public record ProxyResponse(int status, String contentType, String body) {
    }

    private final ProxyProperties properties;
    private final ToolRegistry registry;
    private final ToolCallRepository repository;
    private final RateLimiter rateLimiter;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final GatewayMetrics metrics;

    public ToolProxyService(
            ProxyProperties properties,
            ToolRegistry registry,
            ToolCallRepository repository,
            RateLimiter rateLimiter,
            ObjectMapper objectMapper,
            GatewayMetrics metrics) {
        this.properties = properties;
        this.registry = registry;
        this.repository = repository;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public ProxyResponse invoke(String rawToolId, String rawAction, String rawCaller, String contentType, String body) {
        String toolId = rawToolId == null ? "" : rawToolId.trim();
        String action = truncate(rawAction == null || rawAction.isBlank() ? "invoke" : rawAction.trim(), 64);
        String caller = truncate(rawCaller == null || rawCaller.isBlank() ? "unknown" : rawCaller.trim(), 128);

        if (registry.all().stream().noneMatch(tool -> tool.id().equals(toolId))) {
            return error(404, "tool_not_found", toolId, "unknown tool: " + toolId);
        }
        if (!rateLimiter.allow(caller)) {
            metrics.rateLimited("invoke");
            record(toolId, action, "blocked", 0, caller, "rate_limited");
            return error(429, "rate_limited", toolId, "too many requests");
        }
        String backend = properties.getBackends().get(toolId);
        if (backend == null || backend.isBlank()) {
            record(toolId, action, "failed", 0, caller, "upstream_not_configured");
            return error(503, "upstream_not_configured", toolId, "no backend configured for " + toolId);
        }

        URI target;
        try {
            target = URI.create(backend.trim());
            if (target.getScheme() == null || target.getHost() == null) {
                throw new IllegalArgumentException("absolute URL required");
            }
        } catch (IllegalArgumentException ex) {
            record(toolId, action, "failed", 0, caller, "invalid_backend_url");
            return error(503, "upstream_not_configured", toolId, "invalid backend URL for " + toolId);
        }

        String safeBody = body == null ? "" : body;
        String requestContentType = contentType == null || contentType.isBlank() ? "application/json" : contentType;
        int maxAttempts = properties.getMaxRetries() + 1;
        long startNanos = System.nanoTime();
        int attempts = 0;
        String failureKind = null;
        String failureDetail = null;
        HttpResponse<String> response = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            attempts = attempt;
            try {
                HttpRequest request = HttpRequest.newBuilder(target)
                        .timeout(Duration.ofMillis(properties.getReadTimeoutMs()))
                        .header("Content-Type", requestContentType)
                        .header("Accept", "application/json, */*")
                        .POST(HttpRequest.BodyPublishers.ofString(safeBody))
                        .build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                failureKind = null;
                failureDetail = null;
                int status = response.statusCode();
                if (status < 500 || attempt == maxAttempts) {
                    break;
                }
            } catch (HttpTimeoutException ex) {
                response = null;
                failureKind = "timeout";
                failureDetail = ex.getMessage();
            } catch (IOException ex) {
                response = null;
                failureKind = "unreachable";
                failureDetail = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                response = null;
                failureKind = "interrupted";
                failureDetail = "request interrupted";
                break;
            }
            if (attempt < maxAttempts) {
                sleepBeforeRetry();
            }
        }

        long latencyMs = Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
        if (failureKind != null || response == null) {
            String kind = failureKind == null ? "unreachable" : failureKind;
            String error = "timeout".equals(kind) ? "upstream_timeout" : "upstream_unreachable";
            int status = "timeout".equals(kind) ? 504 : 502;
            record(toolId, action, "failed", latencyMs, caller, kind + " after " + attempts + " attempt(s)");
            return error(status, error, toolId, "upstream " + kind + " after " + attempts + " attempt(s)");
        }

        int upstreamStatus = response.statusCode();
        String upstreamContentType = response.headers().firstValue("Content-Type").orElse("application/json");
        if (upstreamStatus >= 500) {
            record(toolId, action, "failed", latencyMs, caller,
                    "upstream HTTP " + upstreamStatus + " after " + attempts + " attempt(s)");
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("error", "upstream_error");
            details.put("tool", toolId);
            details.put("upstreamStatus", upstreamStatus);
            details.put("attempts", attempts);
            return new ProxyResponse(502, "application/json", toJson(details));
        }

        boolean success = upstreamStatus >= 200 && upstreamStatus < 300;
        record(toolId, action, success ? "success" : "failed", latencyMs, caller,
                "upstream HTTP " + upstreamStatus + " after " + attempts + " attempt(s)");
        return new ProxyResponse(upstreamStatus, upstreamContentType, response.body());
    }

    private void sleepBeforeRetry() {
        long backoff = properties.getRetryBackoffMs();
        if (backoff <= 0) {
            return;
        }
        try {
            Thread.sleep(backoff);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void record(String tool, String action, String status, long latencyMs, String caller, String note) {
        repository.save(new ToolCall(tool, action, status, latencyMs, caller, truncate(note, 500), Instant.now()));
        metrics.toolInvocation(tool, status);
    }

    private ProxyResponse error(int status, String code, String tool, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("tool", tool);
        body.put("message", message);
        return new ProxyResponse(status, "application/json", toJson(body));
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"serialization_error\"}";
        }
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
