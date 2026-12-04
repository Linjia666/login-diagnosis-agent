package com.lin.logindiagnosis.memory.result;

import com.lin.logindiagnosis.memory.ExtractedMemory;
import dev.langchain4j.model.output.structured.Description;

import java.util.List;

// 提炼结果的包装：框架对“集合套在对象里”的结构化输出支持更好，所以不直接返回 List
public record MemoryExtractionResult(
        @Description("抽取到的记忆列表，没有值得保存的内容时为空列表")
        List<ExtractedMemory> memories
) {
}
