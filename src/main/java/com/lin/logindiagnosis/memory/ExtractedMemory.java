package com.lin.logindiagnosis.memory;

import dev.langchain4j.model.output.structured.Description;

// 提炼结果的一条：模型从对话里抽出的一个值得长期保存的事实
// 字段上的 @Description 是写给模型看的说明书，告诉它每个字段该填什么
public record ExtractedMemory(
        @Description("记忆的键，用英文小写下划线命名，如 notify_email、lock_issue_policy")
        String key,

        @Description("记忆的值，具体内容，如 ops@lin.com")
        String value,

        @Description("类型：preference 表示用户偏好，fact 表示已确认的事实")
        String type,

        @Description("这条记忆的人话描述，一句话")
        String description,

        @Description("可信度 0 到 1：用户亲口明说的给 0.9 以上，只是推测的给 0.5 以下")
        double confidence
) {
}