package com.lin.logindiagnosis.tool;

import com.lin.logindiagnosis.memory.Service.AgentMemoryService;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// 长期记忆工具：让诊断 Agent 在对话中能主动查询“这个用户以前交代过什么”
@Component
@RequiredArgsConstructor
public class MemoryTool {

    private final AgentMemoryService agentMemoryService;

    // @Tool：查当前用户的全部长期记忆（偏好、历史事实）
    // 涉及通知方式、处理习惯、用户以前交代过的事时，Agent 应该先查这里
    @Tool("查询当前用户的长期记忆，包括用户偏好和已确认的历史事实")
    public String recallMemories() {
        List<Map<String, Object>> memories = agentMemoryService.findAllActive(
                "user_10001", "login_diagnosis_agent");
        if (memories.isEmpty()) {
            return "该用户暂无长期记忆";
        }
        // 把每条记忆拼成一行人话，方便模型直接读
        return memories.stream()
                .map(m -> m.get("content_key") + "：" + m.get("content_value")
                        + "（" + m.get("description") + "）")
                .collect(Collectors.joining("\n"));
    }
}