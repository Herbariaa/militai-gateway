package top.militai.gateway;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class GatewayController {
    private final ToolCallRepository repository;
    private final ToolRegistry registry;
    private final RateLimiter rateLimiter;
    private final ToolProxyService proxyService;
    private final AuthService authService;
    private final GatewayMetrics metrics;

    public GatewayController(
            ToolCallRepository repository,
            ToolRegistry registry,
            RateLimiter rateLimiter,
            ToolProxyService proxyService,
            AuthService authService,
            GatewayMetrics metrics) {
        this.repository = repository;
        this.registry = registry;
        this.rateLimiter = rateLimiter;
        this.proxyService = proxyService;
        this.authService = authService;
        this.metrics = metrics;
    }

    public record CallRequest(
            @NotBlank @Size(max = 64) String tool,
            @NotBlank @Size(max = 64) String action,
            @NotBlank @Pattern(regexp = "success|failed|blocked") String status,
            @NotNull @Min(0) Long latencyMs,
            @Size(max = 128) String caller,
            @Size(max = 500) String note) {
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "service", "militai-gateway", "version", "0.4.0");
    }

    @GetMapping("/tools")
    public List<ToolRegistry.ToolInfo> tools() {
        return registry.all();
    }

    @PostMapping("/calls")
    public ResponseEntity<Map<String, Object>> createCall(
            @Valid @RequestBody CallRequest request, HttpServletRequest httpRequest) {
        AuthPrincipal principal = authService.requireWrite(httpRequest);
        String tool = request.tool().trim();
        authService.require("record", tool, principal);
        String caller;
        if (principal != null) {
            caller = principal.subject();
        } else {
            caller = (request.caller() == null || request.caller().isBlank())
                    ? httpRequest.getRemoteAddr()
                    : request.caller().trim();
        }
        if (!rateLimiter.allow(caller)) {
            metrics.rateLimited("calls");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "rate_limited");
            body.put("message", "too many requests");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(body);
        }
        ToolCall saved = repository.save(new ToolCall(
                request.tool().trim(), request.action().trim(), request.status(),
                request.latencyMs(), caller, request.note(), Instant.now()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", saved.getId(),
                "tool", saved.getTool(),
                "status", saved.getStatus(),
                "latencyMs", saved.getLatencyMs(),
                "caller", saved.getCaller(),
                "createdAt", saved.getCreatedAt().toString()));
    }

    @GetMapping("/calls")
    public List<ToolCall> recentCalls() {
        return repository.findTop50ByOrderByCreatedAtDesc();
    }

    @GetMapping("/calls/stats")
    public Map<String, Object> stats() {
        List<ToolCall> calls = repository.findAll();
        long total = calls.size();
        long success = calls.stream().filter(c -> "success".equals(c.getStatus())).count();
        long failed = calls.stream().filter(c -> "failed".equals(c.getStatus())).count();
        long blocked = calls.stream().filter(c -> "blocked".equals(c.getStatus())).count();
        double avgLatency = calls.stream().mapToLong(ToolCall::getLatencyMs).average().orElse(0.0);
        Map<String, Long> byTool = new LinkedHashMap<>();
        for (ToolCall call : calls) {
            byTool.merge(call.getTool(), 1L, Long::sum);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("success", success);
        result.put("failed", failed);
        result.put("blocked", blocked);
        result.put("avgLatencyMs", avgLatency);
        result.put("byTool", byTool);
        return result;
    }

    @PostMapping("/tools/{id}/invoke")
    public ResponseEntity<String> invokeTool(
            @PathVariable String id,
            @RequestBody(required = false) String body,
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestHeader(value = "X-Action", required = false) String action,
            @RequestHeader(value = "X-Caller", required = false) String callerHeader,
            HttpServletRequest httpRequest) {
        AuthPrincipal principal = authService.requireWrite(httpRequest);
        authService.require("invoke", id, principal);
        String caller;
        if (principal != null) {
            caller = principal.subject();
        } else {
            caller = (callerHeader == null || callerHeader.isBlank())
                    ? httpRequest.getRemoteAddr()
                    : callerHeader;
        }
        ToolProxyService.ProxyResponse result = proxyService.invoke(id, action, caller, contentType, body);
        MediaType mediaType;
        try {
            mediaType = result.contentType() == null || result.contentType().isBlank()
                    ? MediaType.APPLICATION_JSON
                    : MediaType.parseMediaType(result.contentType());
        } catch (IllegalArgumentException ex) {
            mediaType = MediaType.APPLICATION_JSON;
        }
        return ResponseEntity.status(result.status()).contentType(mediaType).body(result.body());
    }
}
