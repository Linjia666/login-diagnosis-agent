# 智能登录故障诊断 Agent

面向 IT 运维人员的登录故障诊断助手：运维用一句自然语言提问，Agent 自主调用工具查询账号状态与登录日志，交叉印证后给出结构化的诊断结论、证据和处理建议。

## 技术栈

- Java 17 / Spring Boot 3.5.7
- LangChain4j 1.1.0（AiServices + 工具调用）
- 智谱 GLM（glm-4-flash，经 OpenAI 兼容接口接入）
- Lombok、JUnit 5

## 核心设计

- **工具层**：AccountTool（查账号状态）、LoginLogTool（查登录日志），通过 @Tool 注解暴露给模型，模型根据问题自主决定调用顺序
- **证据规则**：系统提示词强制要求先查证再下结论，账号状态与日志原因码双路印证；查无此账号时如实返回，不编造
- **结构化输出**：诊断结果固定为 conclusion / evidence / suggestion 三个字段，接口以 JSON 返回
- **对话记忆**：按 sessionId 隔离的窗口记忆（最近 10 条），支持连续追问
- **数据层**：当前为内存模拟的登录系统留痕数据（账号表 + 登录日志），接口与真实数据库查询一致，后续可替换为 MySQL / Redis

## 接口

POST /api/diagnose
请求体：{"sessionId": "s1", "question": "帮我看看 lisi 为什么登录失败"}
返回：{"conclusion": "...", "evidence": ["..."], "suggestion": "..."}

## 运行

1. 设置环境变量 BIGMODEL_API_KEY 为智谱开放平台的 API Key
2. mvn spring-boot:run，服务运行在 8081 端口
3. 可用项目根目录的 diagnose.http 直接发送示例请求

## 测试

- 工具层单元测试 5 个（JUnit 5），覆盖锁定、令牌过期、查无此人等场景
- Agent 评测集 10 条（不同问法与口吻），诊断结论通过率 10/10