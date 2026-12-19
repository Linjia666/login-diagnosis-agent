# 智能登录故障诊断 Agent

面向 IT 运维人员的登录故障排查系统。核心是一个***\*闭环排查任务系统\****：运维提交一句“帮我排查用户 A 登录失败”，系统自动创建排查任务、制定计划、逐步收集证据，在需要人工处理时挂起等待回执，处理后复查验证，最终给出结论与未完成事项——全过程落库形成可回放的证据链。同时保留一句话问答通道：主管 Agent 自动分诊，诊断专家与手册专家协作给出即时诊断。

## 闭环排查任务系统（核心）

一次排查就是一张工单，任务按状态机流转：

```
CREATED → PLANNING → INVESTIGATING → WAITING_HUMAN → VERIFYING → CONCLUDED
```

- ***\*流程归代码、判断归模型\****：状态推进、工具执行、证据落库全部由代码驱动；LLM 只在三个判断点介入——制定计划（InvestigationPlanner）、步后判断（StepJudge，决定继续或紧急收束）、验收（TaskVerifier，只认复查的新证据，不认“应该处理好了”）
- ***\*证据链\****：任务与每一步（动作 / 工具 / 期望证据 / 原始证据 / 本步判断）持久化在 MySQL 的 `investigation_task` / `investigation_step` 两张表中，任务详情可逐步回放
- ***\*人工关口\****：计划中需要动手的步骤（如在管理后台解锁账号）标记为 HUMAN，任务执行到此挂起（WAITING_HUMAN）；Agent 全程只读，处理动作发生在登录系统侧，完成后回执恢复任务
- ***\*复查验收\****：恢复后重新采集账号状态作为新证据追加进证据链，验收通过才 CONCLUDED；未通过则回到人工关口，并把阶段结论与未完成事项如实落库，不假装办完

## 功能全景

- ***\*多 Agent 协作\****：主管 Agent（统一入口）按问题类型分诊，诊断专家与手册专家以工具形式被调用（Agent as Tool），混合问题自动汇总
- ***\*工具诊断\****：账号状态 + 登录日志双路查证后给出结构化诊断（结论 / 证据 / 建议），查无此账号如实返回，不编造
- ***\*流式输出\****：诊断过程支持 SSE 流式返回（TokenStream + SseEmitter）
- ***\*混合检索 RAG\****：运维手册按章节切分，向量检索（embedding-3）+ 自研关键词检索（原因码精确匹配 + 双字重叠打分）双路召回，RRF 排名融合，回答标注依据章节
- ***\*四层记忆系统\****：
- 短期记忆：版本化快照存储（MySQL），每次保存新增版本、永不覆盖，可回溯
- 摘要压缩：对话超限时旧消息由模型压缩为摘要，封顶上下文成本
- 结构化长期记忆：参考企业级 Memory Schema 设计（身份 / 类型 / 来源 / 可信度 / 版本 / 生命周期），同 key 写入自动版本流转（旧版标记 SUPERSEDED）
- 自动提炼与召回：每轮对话后由专用提炼模型抽取事实与偏好（可信度闸门过滤），后续会话经记忆工具自动召回
- ***\*邮件通知编排\****：诊断结论涉及账号锁定时，代码层查长期记忆中的通知邮箱并真实发送通知邮件（QQ 邮箱 SMTP）——有副作用的动作由代码编排执行，不依赖模型自觉调用
- ***\*身份隔离\****：请求级 userId 经 ThreadLocal 上下文贯穿调用链，长期记忆与通知按用户隔离，不同用户的诊断互不串扰
- ***\*可观测性\****：ChatModelListener 记录每次模型调用的消息数、工具调用、token 用量、耗时与结束原因，Agent 行为全程可追溯

## 技术栈

- Java 17 / Spring Boot 3.5.7
- LangChain4j 1.1.0（AiServices、工具调用、RAG、ChatMemoryStore、ChatModelListener）
- 智谱 GLM：glm-4-flash（对话 / 诊断 / 提炼 / 计划 / 验收）、embedding-3（向量化），经 OpenAI 兼容接口接入
- MySQL 8 + MyBatis（XML Mapper；主工程库 `login_agent` 存记忆与排查任务，登录系统真源在 auth-service 的 `auth_demo` 库）
- Spring Mail（SMTP 邮件通知）
- Lombok、JUnit 5

## 接口

| 接口                         | 说明                                                         |
| ---------------------------- | ------------------------------------------------------------ |
| POST /api/tasks              | 提单：`{"targetUsername": "lisi", "problem": "帮我排查 lisi 登录失败的问题"}`，创建任务并生成排查计划落库 |
| POST /api/tasks/{id}/execute | 执行任务：按计划逐步取证，遇人工步挂起                       |
| POST /api/tasks/{id}/resume  | 人工处理回执：触发复查验收，生成结论与未完成事项并收尾       |
| GET /api/tasks/{id}          | 任务详情：状态、结论、全部步骤的证据链                       |
| POST /api/admin/unlock       | 管理员解锁账号——转发 auth-service 的 `/api/admin/unlock`，对外保持 `username` + `unlocked`；auth 不可达时返回 `unlocked=false` 与错误信息 |
| POST /api/events/login-failed | 接收 auth-service 投递的登录失败事件（需 `X-Internal-Key`），按 `eventId` 去重并触发自动建单/忽略规则 |
| GET /api/events/{eventId}    | 按事件 ID 查询处理状态                                       |
| GET /api/events              | 按 `username` 查询最近事件列表（可选 `limit`，默认 10）      |
| POST /api/events/reprocess   | 重扫未处理事件（幂等，需 `X-Internal-Key`）                   |
| POST /api/ask                | 主管统一入口：`{"question": "lisi为什么登录失败？按手册锁定后怎么处理"}`，自动分诊并汇总 |
| POST /api/diagnose           | 直连诊断：`{"sessionId": "s1", "question": "帮我看看 lisi 为什么登录失败"}`，返回结构化诊断 JSON |
| GET /api/diagnose/stream     | 流式诊断（SSE）                                              |
| GET /api/handbook/ask        | 手册问答（RAG），回答标注依据章节                            |
| POST / GET /api/memory       | 长期记忆的手动写入与查询（调试用）                           |
| GET /api/memory/history      | 某条记忆的完整版本历史                                       |

## 运行

前置：
- 本机 MySQL 已启动，并建库 `login_agent` 与 `auth_demo`（表由各自 `schema.sql` 在启动时自动创建）。
- 问答线使用 MCP Server 时，先打包独立 MCP Server：`mvn -f mcp-server/pom.xml clean package`（默认路径 `mcp-server/target/login-mcp-server-1.0.0.jar`，可用配置 `mcp.server.jar` 覆盖）。

设置环境变量（密钥一律不进代码、不进仓库）：

- `BIGMODEL_API_KEY`：智谱开放平台 API Key
- `QQ_MAIL_AUTH_CODE`：QQ 邮箱 SMTP 授权码（仅邮件通知功能需要）

启动两个服务：

```
# 登录系统服务（8082，库 auth_demo）
cd auth-service && mvn spring-boot:run

# 主工程（8081，库 login_agent）；回到仓库根目录执行
mvn spring-boot:run
```

`/api/admin/unlock` 会转发到 auth-service，闭环演示时两个服务都需运行；`auth.base-url` 默认 `http://localhost:8082`，可用环境变量 `AUTH_BASE_URL` 覆盖。`.http` 草稿文件已移出仓库并加入 `.gitignore`。

## 测试与评测

- 当前仓库仅保留 Spring Boot 上下文加载测试（`LoginDiagnosisAgentApplicationTests`）；原工具层 7 个单元测试随 `FakeDataStore` 退役删除
- Agent 评测集 10 条（2026-12-04 内存假数据时期实测）：诊断结论通过率 10/10
- 登录系统切到 auth-service 真实数据后的全流程演示（自动建单、解锁闭环、令牌/密码过期、问答线与降级）见 `docs/路线图三期收口记录.md`

## 数据说明

登录系统数据由独立 `auth-service`（8082，库 `auth_demo`）真实持久化：账号、登录记录、令牌与登录失败事件均走 MySQL，主工程不直连 `auth_demo`——问答线经 MCP Server、任务线与解锁经 `AuthInternalClient` 调用 auth 的 HTTP 接口；模拟种子 `FakeDataStore` 已退役。Agent 自身的数据（对话快照、长期记忆、排查任务与步骤、登录事件）持久化在 `login_agent` 库中。