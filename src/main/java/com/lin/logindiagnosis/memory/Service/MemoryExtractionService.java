package com.lin.logindiagnosis.memory.Service;

import com.lin.logindiagnosis.agent.MemoryExtractor;
import com.lin.logindiagnosis.memory.ExtractedMemory;
import com.lin.logindiagnosis.memory.result.MemoryExtractionResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

// 提炼服务：对话结束后被调用，把这一轮对话变成长期记忆存进 agent_memory
@Service
@RequiredArgsConstructor
public class MemoryExtractionService {

    // 写记忆时统一用的 Agent 标识
    private static final String AGENT_ID = "login_diagnosis_agent";

    // 可信度门槛：低于这个值的提炼结果不入库，防止记忆被模型的猜测污染
    private static final double CONFIDENCE_THRESHOLD = 0.7;

    private final MemoryExtractor memoryExtractor;
    private final AgentMemoryService agentMemoryService;

        // 后面过滤、入库的代码不动
    // 入口：给它用户 id 和这一轮的对话文本，它自己完成“提炼→过滤→入库”
    public void extractAndSave(String userId, String conversationText) {
//        List<ExtractedMemory> extracted = extractWithRetry(conversationText);

        MemoryExtractionResult result = memoryExtractor.extract(conversationText);
        List<ExtractedMemory> extracted = result.memories() == null ? List.of() : result.memories();

        for (ExtractedMemory memory : extracted) {
            // 闸门：可信度不够的直接扔掉，不进库
            if (memory.confidence() < CONFIDENCE_THRESHOLD) {
                System.out.println("提炼结果可信度不足，丢弃：" + memory.key());
                continue;
            }
            // 入库：走 AgentMemoryService，同 key 自动升版本那套规则照样生效
            agentMemoryService.save(userId, AGENT_ID, memory.type(), memory.key(),
                    memory.value(), memory.description(), "inferred");
            System.out.println("自动提炼并保存记忆：" + memory.key() + " = " + memory.value());
        }
    }
}