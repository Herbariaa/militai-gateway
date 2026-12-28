package top.militai.gateway;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class GatewayApiTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ToolCallRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    private String payload(String tool, String status, String caller) {
        return "{\"tool\":\"" + tool + "\",\"action\":\"convert\",\"status\":\"" + status
                + "\",\"latencyMs\":120,\"caller\":\"" + caller + "\",\"note\":\"test\"}";
    }

    @Test
    void healthAndTools() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("militai-gateway"));
        mvc.perform(get("/api/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)))
                .andExpect(jsonPath("$[0].id").value("any2md"));
    }

    @Test
    void createCallsAndReadStats() throws Exception {
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("any2md", "success", "stats-user")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tool").value("any2md"));
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("docrag", "failed", "stats-user")))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/calls/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.success").value(1))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.avgLatencyMs").value(120.0))
                .andExpect(jsonPath("$.byTool.any2md").value(1))
                .andExpect(jsonPath("$.byTool.docrag").value(1));
        mvc.perform(get("/api/calls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void rateLimitReturns429AfterLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                            .content(payload("any2md", "success", "limit-user")))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("any2md", "success", "limit-user")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("rate_limited"));
    }

    @Test
    void validationRejectsBadStatus() throws Exception {
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("any2md", "unknown", "validation-user")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"));
    }

    @Test
    void prometheusEndpointExposesRateLimitMetrics() throws Exception {
        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                    .content(payload("any2md", "success", "metrics-user")));
        }
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("gateway_rate_limit_rejections_total")))
                .andExpect(content().string(containsString("endpoint=\"calls\"")))
                .andExpect(content().string(containsString("http_server_requests_seconds")));
    }
}
