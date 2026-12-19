package com.lin.logindiagnosis.modelconfig;

// 对话模型的固定调用参数：与切换前 LlmConfig 里的硬编码保持一致
// 主对话（诊断/规划/判定/验证/提问）用一套；记忆提炼单独一套（低温度、限长、JSON 模式）
public final class ModelOptions {

    private ModelOptions() {
    }

    // 主对话：temperature 0.3，非流式超时 60s，流式超时 120s
    public static final double CHAT_TEMPERATURE = 0.3;
    public static final long CHAT_TIMEOUT_SECONDS = 60;
    public static final long STREAMING_TIMEOUT_SECONDS = 120;

    // 记忆提炼：temperature 0.1、最大 2048 token、JSON 对象模式
    public static final double EXTRACTOR_TEMPERATURE = 0.1;
    public static final long EXTRACTOR_TIMEOUT_SECONDS = 60;
    public static final int EXTRACTOR_MAX_TOKENS = 2048;
    public static final String EXTRACTOR_RESPONSE_FORMAT = "json_object";

    // 测试连接：最小请求，超时比常规短，不重试
    public static final long TEST_TIMEOUT_SECONDS = 20;
    public static final int TEST_MAX_TOKENS = 8;
    public static final String TEST_PROMPT = "Reply with OK only.";
}
