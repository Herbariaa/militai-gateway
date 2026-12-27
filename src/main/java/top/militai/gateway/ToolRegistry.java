package top.militai.gateway;

import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ToolRegistry {
    public record ToolInfo(String id, String name, String repo, String path, String description) {
    }

    private final List<ToolInfo> tools = List.of(
        new ToolInfo("any2md", "Any2MD", "https://github.com/Herbariaa/any2md", "https://www.militai.top/#/tools/word2md",
            "DOCX / PDF / 图片 / 音频 / 视频 → Markdown"),
        new ToolInfo("docrag", "docrag", "https://github.com/Herbariaa/docrag", "https://www.militai.top/#/tools/docrag",
            "中文 RAG 检索与引用式问答"),
        new ToolInfo("invest-opt-engine", "invest-opt-engine", "https://github.com/Herbariaa/invest-opt-engine", "https://www.militai.top/#/tools/portfolio",
            "带约束的均值-方差组合优化"),
        new ToolInfo("agent-guard", "agent-guard", "https://github.com/Herbariaa/agent-guard", "https://www.militai.top/#/tools/agent-guard",
            "工具调用型 Agent 的运行时护栏")
    );

    public List<ToolInfo> all() {
        return tools;
    }
}
