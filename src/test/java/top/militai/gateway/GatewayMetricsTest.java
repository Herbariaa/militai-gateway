package top.militai.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class GatewayMetricsTest {
    @Test
    void recordsRateLimitAndToolInvocationCounters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        GatewayMetrics metrics = new GatewayMetrics(registry);

        metrics.rateLimited("invoke");
        metrics.toolInvocation("docrag", "success");
        metrics.toolInvocation("docrag", "failed");
        metrics.toolInvocation("docrag", "failed");

        assertThat(registry.get("gateway.rate_limit.rejections").tag("endpoint", "invoke")
                        .counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("gateway.tool.invocations").tags("tool", "docrag", "status", "success")
                        .counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("gateway.tool.invocations").tags("tool", "docrag", "status", "failed")
                        .counter().count())
                .isEqualTo(2.0);
    }
}
