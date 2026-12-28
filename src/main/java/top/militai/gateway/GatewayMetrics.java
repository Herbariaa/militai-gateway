package top.militai.gateway;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class GatewayMetrics {
    private final MeterRegistry registry;

    public GatewayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Count of requests rejected by the rate limiter; exported as gateway_rate_limit_rejections_total. */
    public void rateLimited(String endpoint) {
        Counter.builder("gateway.rate_limit.rejections")
                .description("Requests rejected by the gateway rate limiter")
                .tag("endpoint", endpoint == null || endpoint.isBlank() ? "unknown" : endpoint)
                .register(registry)
                .increment();
    }

    /** Count of proxied tool invocations by tool and outcome; exported as gateway_tool_invocations_total. */
    public void toolInvocation(String tool, String status) {
        Counter.builder("gateway.tool.invocations")
                .description("Proxied tool invocations by tool and outcome")
                .tag("tool", tool == null || tool.isBlank() ? "unknown" : tool)
                .tag("status", status == null || status.isBlank() ? "unknown" : status)
                .register(registry)
                .increment();
    }
}
