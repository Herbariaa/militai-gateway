package top.militai.gateway;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "tool_calls")
public class ToolCall {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String tool;

    @Column(nullable = false, length = 64)
    private String action;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "latency_ms", nullable = false)
    private Long latencyMs;

    @Column(length = 128)
    private String caller;

    @Column(length = 500)
    private String note;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ToolCall() {
    }

    public ToolCall(String tool, String action, String status, Long latencyMs, String caller, String note, Instant createdAt) {
        this.tool = tool;
        this.action = action;
        this.status = status;
        this.latencyMs = latencyMs;
        this.caller = caller;
        this.note = note;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public String getTool() { return tool; }
    public String getAction() { return action; }
    public String getStatus() { return status; }
    public Long getLatencyMs() { return latencyMs; }
    public String getCaller() { return caller; }
    public String getNote() { return note; }
    public Instant getCreatedAt() { return createdAt; }
}
