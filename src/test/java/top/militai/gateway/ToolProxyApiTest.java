package top.militai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
    "gateway.proxy.connect-timeout-ms=300",
    "gateway.proxy.read-timeout-ms=150",
    "gateway.proxy.max-retries=1",
    "gateway.proxy.retry-backoff-ms=10",
    "gateway.rate-limit.limit=100"
})
@AutoConfigureMockMvc
class ToolProxyApiTest {
    private static final MockWebServer upstream = new MockWebServer();

    static {
        try {
            upstream.start();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void upstreamProperty(DynamicPropertyRegistry registry) {
        registry.add("gateway.proxy.backends.any2md", () -> upstream.url("/convert").toString());
    }

    @AfterAll
    static void shutdownUpstream() throws IOException {
        upstream.shutdown();
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ToolCallRepository repository;

    @Autowired
    private ProxyProperties proxyProperties;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    private MvcResult invoke(String tool, String caller, String action, String body) throws Exception {
        return mvc.perform(post("/api/tools/" + tool + "/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", caller)
                        .header("X-Action", action)
                        .content(body))
                .andReturn();
    }

    @Test
    void forwardsSuccessAndRecordsCall() throws Exception {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                captured.set(request);
                return new MockResponse()
                        .setResponseCode(201)
                        .setHeader("Content-Type", "application/json")
                        .setBody("{\"result\":42}");
            }
        });

        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-success")
                        .header("X-Action", "convert")
                        .content("{\"input\":\"hello\"}"))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.result").value(42));

        RecordedRequest request = captured.get();
        assertThat(request).isNotNull();
        assertThat(request.getPath()).isEqualTo("/convert");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"input\":\"hello\"}");
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getTool()).isEqualTo("any2md");
            assertThat(call.getAction()).isEqualTo("convert");
            assertThat(call.getStatus()).isEqualTo("success");
            assertThat(call.getCaller()).isEqualTo("proxy-success");
            assertThat(call.getLatencyMs()).isGreaterThanOrEqualTo(0);
            assertThat(call.getNote()).contains("HTTP 201");
        });
    }

    @Test
    void timeoutRetriesThenMapsTo504AndRecordsFailure() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse()
                        .setHeadersDelay(400, TimeUnit.MILLISECONDS)
                        .setBody("late");
            }
        });

        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-timeout")
                        .content("{}"))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("upstream_timeout"))
                .andExpect(jsonPath("$.tool").value("any2md"));

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getStatus()).isEqualTo("failed");
            assertThat(call.getNote()).contains("timeout after 2 attempt(s)");
        });
    }

    @Test
    void retriesRetryable5xxThenSucceeds() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (attempts.incrementAndGet() == 1) {
                    return new MockResponse().setResponseCode(503).setBody("busy");
                }
                return new MockResponse().setResponseCode(200).setBody("{\"ok\":true}");
            }
        });

        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-retry-ok")
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getStatus()).isEqualTo("success");
            assertThat(call.getNote()).contains("HTTP 200 after 2 attempt(s)");
        });
    }

    @Test
    void persistent5xxMapsTo502AfterRetries() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse().setResponseCode(500).setBody("broken");
            }
        });

        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-5xx")
                        .content("{}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("upstream_error"))
                .andExpect(jsonPath("$.upstreamStatus").value(500))
                .andExpect(jsonPath("$.attempts").value(2));

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getStatus()).isEqualTo("failed");
            assertThat(call.getNote()).contains("upstream HTTP 500 after 2 attempt(s)");
        });
    }

    @Test
    void upstream4xxPassesThroughWithoutRetry() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                attempts.incrementAndGet();
                return new MockResponse()
                        .setResponseCode(422)
                        .setHeader("Content-Type", "application/json")
                        .setBody("{\"detail\":\"bad input\"}");
            }
        });

        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-4xx")
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("bad input"));

        assertThat(attempts.get()).isEqualTo(1);
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getStatus()).isEqualTo("failed");
            assertThat(call.getNote()).contains("upstream HTTP 422 after 1 attempt(s)");
        });
    }

    @Test
    void unknownToolAndMissingBackendAreMapped() throws Exception {
        mvc.perform(post("/api/tools/nope/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-404")
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("tool_not_found"));

        mvc.perform(post("/api/tools/docrag/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "proxy-503")
                        .content("{}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("upstream_not_configured"));

        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getTool()).isEqualTo("docrag");
            assertThat(call.getStatus()).isEqualTo("failed");
            assertThat(call.getNote()).isEqualTo("upstream_not_configured");
        });
    }

    @Test
    void proxyPropertiesAreBound() {
        assertThat(proxyProperties.getMaxRetries()).isEqualTo(1);
        assertThat(proxyProperties.getReadTimeoutMs()).isEqualTo(150);
        assertThat(proxyProperties.getBackends()).containsKey("any2md");
    }

    @Test
    void prometheusEndpointExposesToolInvocationMetrics() throws Exception {
        upstream.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setBody("{\"ok\":true}");
            }
        });
        mvc.perform(post("/api/tools/any2md/invoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Caller", "metrics-proxy")
                        .content("{}"))
                .andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("gateway_tool_invocations_total")))
                .andExpect(content().string(containsString("tool=\"any2md\"")))
                .andExpect(content().string(containsString("status=\"success\"")));
    }
}
