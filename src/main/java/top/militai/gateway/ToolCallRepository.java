package top.militai.gateway;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ToolCallRepository extends JpaRepository<ToolCall, Long> {
    List<ToolCall> findTop50ByOrderByCreatedAtDesc();
}
