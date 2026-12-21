# 智能登录故障诊断 Agent

![Java](https://img.shields.io/badge/Java-17-orange?style=flat-square)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.7-6DB33F?style=flat-square)
![LangChain4j](https://img.shields.io/badge/LangChain4j-1.1.0-blue?style=flat-square)
![Vue](https://img.shields.io/badge/Vue-3-42b883?style=flat-square)
![MySQL](https://img.shields.io/badge/MySQL-8%2B-4479A1?style=flat-square)

全栈容器化一键启动：`cp .env.example .env` 填 4 个必填项后 `docker compose up -d`（首次会自动构建镜像），浏览器打开 `http://localhost:5173`（详见第六节）；也支持本地开发方式启动（第六节第 5 小节）。

面向 IT 运维的**登录故障排查与诊断系统**：业务登录系统（`auth-service`）产生真实登录记录与失败事件，主工程 Agent 通过事件驱动自动建单、按剧本逐步取证，在需要人工操作时挂起等待，处理完解锁恢复后复查验收并收尾；全过程落库形成可回放的证据链。另保留一句话问答/诊断通道、混合检索手册问答、模型热切换治理、控制台 RBAC 与审计、工单协作与运行质量监控。

> 所有监控指标由后端真实数据 SQL 聚合，前端不估算；分母为 0 或无数据时显示“暂无数据”，不显示假 0%。

---

## 一、架构图

```mermaid
flowchart LR
    subgraph Browser["浏览器"]
        Vue["Vue 3 + Vite 前端<br/>localhost:5173<br/>Element Plus"]
    end

    subgraph AuthSvc["auth-service（登录系统，8082）"]
        Auth["Spring Boot 3.5.7<br/>注册 / 登录 / 令牌校验<br/>管理员解锁·禁用·过期令牌"]
        Sender["LoginEventSender<br/>每 5 秒扫描 outbox"]
    end

    subgraph AgentSvc["主工程 Agent（8081）"]
        Console["控制台层<br/>登录 / RBAC / 审计"]
        Events["事件接收与处理<br/>去重 · 规则建单 · 防风暴"]
        Task["任务执行器<br/>剧本 · Harness 本地工具 · 护栏 · 验收"]
        QA["问答 / 诊断 / 手册 RAG<br/>主管 Agent 分诊"]
        Metrics["运行质量监控<br/>SQL 统计"]
        ModelCfg["模型配置与热切换<br/>AES-GCM 密钥"]
    end

    subgraph MCP["MCP Server（stdio 子进程）"]
        McpSrv["LoginMcpServer<br/>queryAccount<br/>queryLoginRecords"]
    end

    MySQLMain[("MySQL: login_agent")]
    MySQLAuth[("MySQL: auth_demo")]
    LLM["模型供应商（OpenAI 兼容）<br/>对话模型 + embedding-3"]
    Langfuse["Langfuse（可选）"]

    Vue -->|"/agent-api 代理 /api/**"| Console
    Console --> Events
    Console --> Task
    Console --> QA
    Console --> Metrics
    Console --> ModelCfg

    Auth -->|"JDBC 写入"| MySQLAuth
    Sender -->|"读 outbox 并投递"| MySQLAuth
    Sender -->|"POST /api/events/login-failed<br/>X-Internal-Key"| Events

    Events -->|"读写任务/事件"| MySQLMain
    Task -->|"读写任务/步骤/审计"| MySQLMain
    Metrics -->|"只读聚合"| MySQLMain
    ModelCfg -->|"读写配置/切换历史"| MySQLMain

    Console -->|"登录测试台代理<br/>/api/console/auth/**"| Auth
    Task -->|"AuthInternalClient<br/>/internal/* 与 /api/admin/unlock"| Auth
    QA -->|"仅问答/诊断：stdio 拉起 MCP Client"| McpSrv
    McpSrv -->|"GET /internal/accounts/**<br/>X-Internal-Key"| Auth

    Task -->|"对话 / 判定 / 验收"| LLM
    QA -->|"对话 / embedding"| LLM
    Task -.->|"可选观测"| Langfuse
    QA -.->|"可选观测"| Langfuse
```

**数据访问边界**：主工程只直连 `login_agent`，不直连 `auth_demo`。任务线与登录测试台的具体路径：
- 任务取证由**本地 Harness 工具 Handler** 完成：`queryAccount` / `queryLoginRecords` 经 `AuthInternalClient` 调 `auth-service` 的 `/internal/*`（`X-Internal-Key`），`askHandbook` 走本地 RAG；解锁经 `AuthInternalClient` 调 `/api/admin/unlock`。
- 控制台登录测试台的 `/api/console/auth/*` 由主工程 `ConsoleAuthProxyController` 用 HTTP 转发到 `auth-service`（业务 token 放在 `X-LoginLab-Token` 请求头，不暴露给 auth-service 之外）。
- **问答/诊断线**的 `DiagnosisAgent` 才通过 `McpToolProvider` 以 stdio 拉起 MCP Server，调用 `queryAccount` / `queryLoginRecords`；MCP Server 再以 `X-Internal-Key` 调 `auth-service` 的 `/internal/*`。
- `auth-service` 不写 `login_agent`，只通过 `login_event_outbox` 异步投递登录事件。

> 部署形态：浏览器里的前端 → `frontend` 容器（Nginx）；`auth-service` → `auth` 容器；主工程 Agent 及其以 stdio 拉起的 MCP Server → `app` 容器（镜像内置 MCP Server jar）；MySQL 两库 → `mysql` 容器。一键启动见第六节、编排细节见第七节。

---

## 二、核心流程图

一次“连续错密导致锁定 → 自动建单 → 人工解锁 → 复查收尾”的完整链路：

```mermaid
sequenceDiagram
    autonumber
    actor Ops as 运维 / 测试人员
    participant Auth as auth-service :8082
    participant Outbox as auth_demo.login_event_outbox
    participant Agent as 主工程 Agent :8081
    participant DB as login_agent 库
    participant Tool as 任务工具（本地 Harness Handler）
    participant Model as 对话模型

    Ops->>Auth: 第 1、2 次错密 POST /api/auth/login
    Auth->>Outbox: 登录记录 + PASSWORD_WRONG 事件（同一事务）
    Ops->>Auth: 第 3 次错密
    Auth->>Auth: failed_count 达到 3 → 锁定 30 分钟
    Auth->>Outbox: 登录记录 + ACCOUNT_LOCKED 事件（同一事务）
    loop 每 5 秒
        Outbox->>Agent: POST /api/events/login-failed（X-Internal-Key）
    end
    Agent->>DB: 按 event_id 去重（新事件 / 重复 / 冲突）
    Agent->>DB: 规则判定：ACCOUNT_LOCKED 自动建单；同用户同原因已有未完结任务则复用（防风暴）
    Agent->>DB: 创建任务 PLAYBOOK:ACCOUNT_LOCKED 并异步执行
    loop 剧本步骤逐步执行
        Agent->>Agent: PolicyGuard（工具白名单 / 只读 / 预算）
        Agent->>Tool: 执行工具（超时治理 + tool_audit 落库）
        alt queryAccount / queryLoginRecords
            Tool->>Auth: AuthInternalClient 调 /internal/*（X-Internal-Key）
            Auth-->>Tool: 账号 / 登录记录
        else askHandbook
            Tool-->>Tool: 本地 RAG 手册检索
        end
        Tool-->>Agent: 原始证据
        Agent->>Model: StepJudge 步后判定
        Agent->>Agent: PlaybookEvidenceGuard 校验；覆盖模型 finding 时写 audit_log
    end
    Agent->>DB: 遇到 HUMAN 步 → WAITING_HUMAN + waiting_since
    Ops->>Agent: 任务详情点击“解锁并继续”（/api/admin/unlock → resume）
    Agent->>Tool: 复查并追加新证据
    Agent->>Model: TaskVerifier 验收
    Agent->>Agent: 收尾护栏（PlaybookEvidenceGuard / closeOut）
    Agent->>DB: CONCLUDED（验收不通过则回到 WAITING_HUMAN 并记录未完成事项）
```

流转口径补充：
- **任务线与 MCP 的边界**：任务执行走本地 Harness 工具 Handler（`QueryAccountHandler` / `QueryLoginRecordsHandler` 经 `AuthInternalClient` 调 auth，`AskHandbookHandler` 走本地 RAG），**不经过 MCP**；只有问答/诊断线的 `DiagnosisAgent` 通过 `McpToolProvider`（stdio 拉起 MCP Server）查账号与登录记录。
- **自动完成**：无人工步的剧本（如 `TOKEN_EXPIRED`）执行完自动收尾为 `CONCLUDED`；验收/复核未通过时回到 `WAITING_HUMAN`。
- **预算耗尽**：工具调用次数、模型调用次数或执行时长达到预算上限时，任务转为 `BUDGET_EXCEEDED`。
- **事件规则**：`ACCOUNT_LOCKED` / `TOKEN_EXPIRED` / `PASSWORD_EXPIRED` 自动建单；`PASSWORD_WRONG` / `USER_NOT_FOUND` / `ACCOUNT_DISABLED` / `ACCOUNT_EXPIRED` 标记 `IGNORED`。
- **人工介入不丢失**：`waiting_since` 用于等待时长与 SLA（默认 >30 分钟临近、>2 小时超时）。

---

## 三、页面截图

截图均来自本地真实运行环境（1440 宽，已检查画面无密码、token、明文 key），演示账号为 `demo_chen`。

### 任务看板（等待人工 / 超时提醒 / SLA）

![任务看板](docs/images/task-board.png)

### 任务详情（步骤打勾、证据链、人工关口）

![任务详情](docs/images/task-detail.png)

### 事件流（可靠性统计 + 事件列表 + 详情/重处理）

![事件流](docs/images/event-stream.png)

### 模型设置（当前模型、配置列表、切换历史）

![模型设置](docs/images/model-settings.png)

### 运行质量监控（指标卡片、分布、模型维度、趋势）

<details>
<summary>展开查看 1440 宽全高监控页截图</summary>

![运行质量监控](docs/images/metrics-overview.png)

</details>

---

## 四、核心能力清单

以下能力均按当前源码实际实现描述：

1. **事件驱动自动建单 + 防风暴**
   - `auth-service` 将每次登录结果与需投递的事件写入同一事务的 `auth_login_record` + `login_event_outbox`；`LoginEventSender` 每 5 秒批量投递，失败按次数重试，超过上限置 `DEAD`，不影响登录主流程。
   - 主工程按 `event_id` 去重，按规则自动建单或忽略；同用户 + 同原因码已有未完结任务时复用原任务并标记 `is_merged`（防风暴合并）。
   - 支持事件统计与人工重处理：仅处理无 `task_id` 的 `CREATE_FAILED`（可立即）或 `RECEIVED` 且接收已满 5 分钟的事件，其余状态幂等跳过。
2. **剧本排查 + 证据链**
   - 内置剧本：`ACCOUNT_LOCKED`、`TOKEN_EXPIRED`、`PASSWORD_EXPIRED`（`PlaybookLibrary`）。`PlaybookSelector` 用**双证据**选本：账号状态标记（`LOCKED` / 令牌过期 / 密码过期）与最近登录记录里的原因码一致才命中；不一致、账号不存在或 auth 不可达时回退模型规划（`LLM_FREE`，`InvestigationPlanner`）。
   - 每一步持久化动作、工具、期望证据、原始证据、finding；任务详情支持回放全部步骤，证据带可信度标注。
   - 验收由 `TaskVerifier` 完成，只认复查采集的新证据，不认“应该处理好了”。
3. **Harness 工具治理**
   - 任务线工具为本地 Handler（`queryAccount` / `queryLoginRecords` 经 `AuthInternalClient` 调 auth `/internal/*`，`askHandbook` 走本地 RAG）；MCP Server 仅问答/诊断 Agent 通过 `McpToolProvider` 调用。
   - `ToolRegistry` 统一登记与分发工具，每次调用带超时控制并写入 `tool_audit`（工具名、状态、耗时、出参大小）。
   - `TaskContract` 约定目标、允许工具、工具/模型调用次数与执行时长预算、是否允许写操作；`PolicyGuard` 拒绝未登记工具、未授权写工具与超预算调用；诊断任务默认只读。
4. **StepJudge 与确定性护栏**
   - `StepJudge` 在每步工具证据后判定继续/收束等决策；`PlaybookEvidenceGuard` 对步骤 finding 与收尾结论做确定性核对，模型 finding 被证据原文覆盖或结论被拦截时写入 `audit_log`（`action=GUARDRAIL_OVERRIDE`，含 `STEP_FINDING_OVERRIDE` / `CONCLUSION_BLOCK`）。
   - 护栏只做核对与留痕，避免模型脱离原始证据给出结论。
5. **模型热切换治理**
   - 对话模型配置存 `model_config`，API Key 用 `MODEL_CONFIG_MASTER_KEY` 做 AES-GCM 加密（库内只存密文，接口只回掩码，不回明文/密文）；`model_switch_history` 记录每次切换/回滚及操作人、原因。
   - 设为当前前先测试连接，不通过不切换；新任务绑定建单时的配置快照，在途任务不受影响；切换即时生效无需重启。
   - Embedding 固定使用 `embedding-3`，**不随对话模型切换**（避免向量索引失配）。
6. **控制台 RBAC + 审计**
   - 控制台账号存 `sys_user`（BCrypt），会话存 `sys_session`；角色层级 `OBSERVER < OPERATOR < ADMIN`。
   - 所有 `/api/**` 默认经 `ConsoleAuthInterceptor` 鉴权，白名单仅健康检查、登录、auth 探活与内部事件接口；未标注角色的接口直接拒绝；越权返回 403 并写 `ACCESS_DENIED` 审计。
   - 关键操作（登录、任务、模型配置、用户管理、工单协作、敏感查看、护栏触发等）落 `audit_log`，审计查询按角色收窄范围。
7. **工单协作 + 脱敏与可信度**
   - 任务列表支持负责人（全部/我的/未认领）、只看等待人工、SLA 与超时统计；支持认领、转派（必填理由、目标须为启用的 OPERATOR/ADMIN）、备注。
   - 后端统一出参脱敏：OBSERVER 看掩码版，OPERATOR+ 除 secret 类字段仍打码外可看原文；OPERATOR+ 命中敏感内容记 `SENSITIVE_VIEW` 审计。
   - 证据按来源与校验结果标注可信度，前端仅展示后端给出的标注。
8. **运行质量监控**
   - `GET /api/metrics/overview?range=24h|7d|all`（OBSERVER+）返回 15 项指标（每项含 `value`、`numerator`、`denominator`、口径说明与来源表）、4 组业务分布（失败原因 / 处理状态 / 任务状态 / 工具调用）+ 模型绑定统计、按天趋势。
   - 前端监控页支持时间范围切换、指标卡片（口径 tooltip、分子/分母）、纯 CSS 分布条形图、手写 SVG 趋势图、刷新与数据更新时间；图表不引入新依赖。
   - 空数据契约：分母为 0 / 无样本 → `available:false, value:null, reason:"NO_DATA"`；模型调用失败率与平均延迟因未落库 → `reason:"NOT_STORED"`。
9. **问答、诊断与记忆（基础通道）**
   - `SupervisorAgent` 作为统一入口，将诊断专家与手册专家作为工具分诊；`DiagnosisAgent` 经 `McpToolProvider`（stdio 拉起 MCP Server）调用 `queryAccount` / `queryLoginRecords` 查证后给出结构化诊断。
   - 手册 RAG：向量检索（`embedding-3`）+ 关键词检索（原因码字面命中加权、词重叠打分），RRF 融合后注入提示词；`/api/handbook/qa` 返回引用片段。
   - 记忆：MySQL 版本化对话快照、超限摘要压缩、结构化长期记忆（同 key 写入旧版本标记 `SUPERSEDED`）、每轮对话后的记忆提炼；诊断结论包含“锁定”且长期记忆中存在 `notify_email` 时，由代码编排发送通知邮件并写 `email_log`（含防重窗口）。
   - 流式诊断 `/api/diagnose/stream` 为 SSE 响应，但**模型整段生成后统一脱敏再一次性发送**，不是逐 token 推送（避免敏感串跨分片泄漏）。
10. **可观测性（可选）**
   - 配置 `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_SECRET_KEY` 后通过 OpenTelemetry 上报模型调用观测（ChatModelListener）；未配置则不启用。
   - 模型调用失败率/延迟**未写入本地库**，监控页对应两项如实标注未落库，不使用工具数据替代。

---

## 五、技术栈

| 模块 | 技术 |
|---|---|
| 主工程 `src/`（8081） | Java 17、Spring Boot 3.5.7、LangChain4j 1.1.0（AiServices、工具调用、RAG、MCP Client）、MyBatis 3.0.4（XML Mapper）、Spring Security Crypto（BCrypt）、Spring Mail |
| 登录系统 `auth-service/`（8082） | Java 17、Spring Boot 3.5.7、Spring JDBC、MyBatis 3.0.4、BCrypt、Spring Scheduling |
| MCP Server `mcp-server/` | Java 17、MCP Java SDK 0.10.0、Maven Shade 打包为独立 fat jar，stdio 传输；仅问答/诊断 Agent 经 `McpToolProvider` 调用 |
| 前端 `frontend/`（5173） | Vue 3.5、Vite 6、TypeScript 5.7、Vue Router 4、Element Plus 2.9、原生 fetch |
| 存储 | MySQL 8+（两库：`login_agent`、`auth_demo`） |
| 模型 | 智谱 OpenAI 兼容接口（默认对话 `glm-4-flash`，向量 `embedding-3`），对话模型可在控制台热切换 |

---

## 六、快速启动（Docker，推荐）

只需三步：填一份 `.env` → `docker compose up -d` → 打开 `http://localhost:5173` 用 `admin` 登录。

### 1. 生成 `.env` 并填 4 个必填项

```bash
cp .env.example .env
```

编辑 `.env`（模板内有逐项注释）：

| 变量 | 填什么 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | MySQL root 密码（同一个变量同时喂给 mysql / app / auth 三处，改一次三处一致生效） |
| `BIGMODEL_API_KEY` | 你的智谱开放平台 API Key |
| `CONSOLE_ADMIN_PASSWORD` | 控制台首个管理员 `admin` 的登录密码（仅首次种子使用） |
| `MODEL_CONFIG_MASTER_KEY` | Base64 编码的 32 字节主密钥，用下方命令生成 |

生成主密钥（任选其一，把输出整串粘到 `.env`）：

```bash
# Git Bash / Linux / macOS
openssl rand -base64 32
```

```powershell
# Windows PowerShell
$b = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
[Convert]::ToBase64String($b)
```

> `.env` 已被 `.gitignore` 忽略，不要提交；`.env.example` 只有占位符。其余可选变量（`EVENTS_INTERNAL_KEY`、`QQ_EMAIL_USERNAME`、SLA 阈值、Langfuse）见 `.env.example` 注释，不填有默认值。
>
> 缺必填变量不会静默用弱口令：`MYSQL_ROOT_PASSWORD` / `BIGMODEL_API_KEY` 缺失时 `docker compose` 命令直接报错并提示缺哪个变量；`MODEL_CONFIG_MASTER_KEY` 缺失/非法、或首次种子时缺少 `CONSOLE_ADMIN_PASSWORD`，主工程会拒绝启动并在 `docker compose logs app` 打出中文报错明确说明缺什么（如 `未配置环境变量 MODEL_CONFIG_MASTER_KEY（需 Base64 编码的 32 字节主密钥），拒绝启动与保存模型配置`、`控制台管理员种子创建失败：环境变量 CONSOLE_ADMIN_PASSWORD 未配置，拒绝使用默认弱口令启动`）。

### 2. 启动全栈

```bash
docker compose up -d
```

首次会自动构建 3 个业务镜像（主工程 + MCP Server、auth-service、前端；mysql 直接拉官方 `mysql:8` 镜像），约需数分钟；之后再构建会复用 Maven / npm 依赖缓存层（强制重建可加 `--build`）。启动完成后确认全部服务为 `healthy`：

```bash
docker compose ps
```

| 服务 | 容器名 | 端口 | 说明 |
|---|---|---|---|
| `frontend` | `login-agent-frontend` | `5173:80` | Nginx 托管前端，`/agent-api/` 反代到 `app:8081` |
| `app` | `login-agent-app` | `8081:8081` | 主工程 Agent，镜像内置 MCP Server jar（`MCP_SERVER_JAR=/app/mcp/login-mcp-server-1.0.0.jar`） |
| `auth` | `login-agent-auth` | `127.0.0.1:8082:8082` | 登录系统服务；调试口可选，主工程走内部网络 `http://auth:8082` |
| `mysql` | `login-agent-mysql` | `127.0.0.1:3307:3306` | 首次初始化空卷时由 `docker/mysql/init/01-databases.sql` 创建 `login_agent` 与 `auth_demo` 两库，表由应用 `schema.sql` 启动时自动建 |

> 国内网络拉基础镜像慢时，可先按 `docker.m.daocloud.io/library/<镜像>` 前缀拉取再 `docker tag` 回标准名（如 `docker pull docker.m.daocloud.io/library/node:20-alpine && docker tag docker.m.daocloud.io/library/node:20-alpine node:20-alpine`），Dockerfile 内保持标准镜像名。npm 依赖慢时可给前端构建传 `--build-arg NPM_REGISTRY=https://registry.npmmirror.com`。

### 3. 打开控制台

1. 浏览器打开 `http://localhost:5173/login`。
2. 使用 `CONSOLE_ADMIN_USERNAME`（默认 `admin`）与 `.env` 里的 `CONSOLE_ADMIN_PASSWORD` 登录。
3. `sys_user` 为空时首次启动自动创建该管理员；之后启动检测到已有用户即跳过种子，修改环境变量不会覆盖已有用户。

### 4. 造一个“锁定 → 自动建单”

1. 进入“登录测试台”，注册一个业务账号（例如 `demo_user` + 自定义密码）。
2. 用**错误密码**连续登录 3 次：前 2 次 `PASSWORD_WRONG`，第 3 次锁定并记录 `ACCOUNT_LOCKED`。
3. 最多等待约 15 秒（auth 每 5 秒投递 outbox 事件 → 主工程建单执行）：进入“Agent 任务看板”，`demo_user` 出现 `PLAYBOOK:ACCOUNT_LOCKED` 自动任务，状态先“排查中”，随后“等待人工（WAITING_HUMAN）”。
4. 打开任务详情：步骤 #1~#3 已打勾、#4 为 `HUMAN / WAITING_HUMAN`；点击“解锁并继续”，系统解锁账号并复查验收，任务最终“已收尾（CONCLUDED）”。
5. “事件流”可看到同一账号 3 条事件（2 条忽略 + 1 条已建单）；“模型设置”有首启种子配置；“运行质量监控”有真实统计。

> 更完整的 5 分钟讲解脚本、每步预期画面与话术见 [`docs/启动与演示手册.md`](docs/启动与演示手册.md)。
>
> 常用运维：`docker compose logs -f app`；`docker compose restart`（数据保留）；`docker compose down`（停止但保留 `mysql-data` 卷）；`docker compose down -v`（清空数据库重来）。
>
> **修改 `.env` 中 `MYSQL_ROOT_PASSWORD` 的注意点**：该密码只在 `mysql-data` 卷首次初始化时写入 MySQL。已有卷后再改 `.env`，MySQL 仍是旧密码而 app/auth 用新密码会连不上，需要 `docker compose down -v` 重建卷（会清空数据）或在 MySQL 内手工 `ALTER USER`。
>
> **从旧版 compose（只有 mysql + app）升级或复用已有 `mysql-data` 卷**：初始化脚本 `docker/mysql/init/01-databases.sql` 只在空卷首次启动时执行，旧卷里没有 `auth_demo` 库，`auth` 会因 `Unknown database 'auth_demo'` 启动失败。请先执行 `docker compose down -v` 清掉旧卷再 `docker compose up -d`（旧演示数据会丢失）。

### 5. 本地开发启动（次选，不用 Docker）

需要本机 JDK 17 + Maven 3.9+ + MySQL 8+ + Node.js 18+。

#### (1) 建库

只需创建两个空库，表结构由各自的 `schema.sql` 启动时自动创建（`spring.sql.init.mode=always`）：

```sql
CREATE DATABASE IF NOT EXISTS login_agent DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS auth_demo  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

> 默认本地数据库连接：`localhost:3306`，用户 `root`、密码 `root`（分别写在 `src/main/resources/application.properties` 与 `auth-service/src/main/resources/application.yml`）。这是本地开发默认值，**生产环境必须改掉并改用环境变量或外部配置注入**。

#### (2) 环境变量（本地终端 export）

Spring Boot 应用**不会自动加载** `.env` 文件，需在启动终端里 `export`（`docker compose` 才会自动读 `.env`）。与 `.env.example` 同名的变量：`BIGMODEL_API_KEY`、`MODEL_CONFIG_MASTER_KEY`、`CONSOLE_ADMIN_PASSWORD`、`CONSOLE_ADMIN_USERNAME`、`QQ_EMAIL_USERNAME`、`EVENTS_INTERNAL_KEY`、`TASK_SLA_NEAR_SECONDS`、`TASK_SLA_OVERDUE_SECONDS`、`LANGFUSE_*`；本地另可用 `AUTH_BASE_URL`（默认 `http://localhost:8082`）与 `MCP_SERVER_JAR`（覆盖 MCP jar 路径）。最简示例：

```bash
# Git Bash
export BIGMODEL_API_KEY="<你的智谱 API Key>"
export MODEL_CONFIG_MASTER_KEY="<openssl rand -base64 32 的输出>"
export CONSOLE_ADMIN_PASSWORD="<你设定的控制台管理员密码>"
```

```powershell
# PowerShell
$env:BIGMODEL_API_KEY = "<你的智谱 API Key>"
$env:MODEL_CONFIG_MASTER_KEY = "<Base64 32 字节>"
$env:CONSOLE_ADMIN_PASSWORD = "<你设定的控制台管理员密码>"
```

> 本地开发补充：`auth-service` 读 `agent.event-url`（环境变量 `AGENT_EVENT_URL`，默认 `http://localhost:8081/api/events/login-failed`）与 `internal.api-key`（环境变量 `INTERNAL_API_KEY`，默认 `dev-internal-key`，须与主工程 `EVENTS_INTERNAL_KEY` 同值）。`QQ_EMAIL_USERNAME` 是 QQ 邮箱 SMTP 授权码（不是邮箱地址），留空不启用邮件。邮件发件地址配置在 `src/main/resources/application.yml` 的 `spring.mail.username`，复用到其他环境时请改为自己的发件地址。

#### (3) 启动顺序（开 3 个终端；先打包 MCP Server）

```bash
# 终端 0：打包 MCP Server（只需一次；产物 mcp-server/target/login-mcp-server-1.0.0.jar）
mvn -f mcp-server/pom.xml clean package -DskipTests
```

```bash
# 终端 1：登录系统服务（8082，库 auth_demo）
cd auth-service
mvn spring-boot:run
```

```bash
# 终端 2：主工程 Agent（8081，库 login_agent），在仓库根目录执行
mvn spring-boot:run
```

```bash
# 终端 3：前端控制台（5173）
cd frontend
npm install      # 首次克隆执行
npm run dev
```

> Maven 依赖已在本地缓存时可给 `mvn` 加 `-o` 离线执行。`McpConfig` 的 `mcp.server.jar` 默认值是作者本机绝对路径，**在其他机器/目录克隆后必须覆盖**（无需改代码；把 `<仓库绝对路径>` 换成实际路径，Windows 用正斜杠 `C:/...`，不要在 Git Bash 里用 `$(pwd)`——它生成的 `/c/...` 路径 JVM 无法访问）：
>
> ```bash
> mvn spring-boot:run -Dspring-boot.run.arguments="--mcp.server.jar=<仓库绝对路径>/mcp-server/target/login-mcp-server-1.0.0.jar"
> ```
>
> 也可设环境变量 `MCP_SERVER_JAR`。MCP jar 缺失或路径不对会导致 `mcpClient` 初始化失败、主工程无法启动。

检查健康状态：

```bash
curl http://localhost:8081/api/health          # 期望：OK
curl -o /dev/null -w "%{http_code}\n" http://localhost:8082/api/auth/me   # 期望：401（无 token）
```

首次登录与“锁定 → 自动建单”演示步骤同 Docker 路径（浏览器打开 `http://localhost:5173/login`），不重复。

---

## 七、全栈容器化说明

- **服务编排**：`docker-compose.yml` 定义 `mysql` → `auth` → `app` → `frontend` 四个服务，依赖通过 `depends_on` + `condition: service_healthy` 串联（mysql healthy → auth healthy → app healthy → frontend），全部 `restart: unless-stopped`。
- **镜像构建**（三个自建服务各一个多阶段 Dockerfile；`mysql` 直接使用官方镜像）：
  - `Dockerfile`（主工程）：阶段 1 `maven:3.9-eclipse-temurin-17` 打主工程 jar；阶段 2 打 `mcp-server` fat jar；阶段 3 `eclipse-temurin:17-jre` 只带两个 jar，`MCP_SERVER_JAR=/app/mcp/login-mcp-server-1.0.0.jar` 覆盖 `McpConfig` 的默认绝对路径；
  - `auth-service/Dockerfile`：Maven 打包 → JRE 运行；
  - `frontend/Dockerfile`：`node:20-alpine` 执行 `npm ci && npm run build` → `nginx:1.27-alpine` 托管 `dist`；`frontend/nginx.conf` 把 `/agent-api/` 反代到 `app:8081`（等价 Vite 代理去前缀，SSE 关闭 `proxy_buffering`，`try_files` 支持 history 路由；`resolver 127.0.0.11` + 变量上游，`app` 重建换 IP 后无需重启 Nginx）；
  - 构建缓存：Maven 先 `COPY pom.xml` + `dependency:go-offline` 再拷源码；前端先 `COPY package.json package-lock.json` + `npm ci` 再拷源码；根 `.dockerignore` 排除 `target`、`frontend`、`auth-service`、`docker`、`docs`、`.git`、`.workbuddy`、`.env` 等，`auth-service/` 与 `frontend/` 各自的 `.dockerignore` 排除 `target`、`node_modules`、`.git` 等。
- **健康检查**：`mysql` 用 `mysqladmin ping -h 127.0.0.1`；`auth` 用 `/api/auth/me` 返回 200/401 判定 HTTP 就绪（项目无 actuator）；`app` 用 `/api/health` 返回 `OK`；`frontend` 用 `wget` 探活 `/`。
- **配置注入**：主工程与 auth 两个应用的数据库地址/密码、内部密钥、auth 地址、MCP 路径、模型/主密钥/管理员密码全部由环境变量注入（auth 端口也由 `SERVER_PORT=8082` 显式注入）；容器内 `AUTH_BASE_URL=http://auth:8082`、auth 的 `AGENT_EVENT_URL=http://app:8081/api/events/login-failed` 均走 compose 服务名而非 `localhost`；`MYSQL_ROOT_PASSWORD` 一个 `.env` 变量同时喂给 mysql / app / auth。
- **镜像体积**（本机实测 `docker images`）：

| 镜像 | 体积（`docker images` 实测） |
|---|---|
| `login-diagnosis-agent-app:latest`（主工程 + MCP Server jar） | 522 MB |
| `login-diagnosis-agent-auth:latest` | 482 MB |
| `login-diagnosis-agent-frontend:latest` | 75.7 MB |

首次全量构建（本机，含容器内 Maven / npm 依赖下载）约 376 秒；代码未改动时再次 `docker compose build` 约 4 秒（全部命中构建缓存层）。

---

## 八、接口总表（共 63 个：主工程 53 + auth-service 10）

权限码说明：`公开` = 白名单放行；`OBSERVER+` / `OPERATOR+` / `ADMIN` = `@RequireRole` 要求的最低角色（层级 `OBSERVER < OPERATOR < ADMIN`）；`内部` = 白名单接口但需 `X-Internal-Key`（或 auth `/internal/*` 需该头）。

### 8.1 系统与问答诊断（主工程 10 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/health` | 公开 | 健康检查，返回 `OK` |
| GET | `/api/chat?msg=` | OBSERVER+ | 简单对话测试入口 |
| POST | `/api/ask` | OBSERVER+ | 主管统一入口，body `{question}`；自动分诊诊断/手册并汇总 |
| POST | `/api/diagnose` | OBSERVER+ | 直连诊断，body `{sessionId, question}`；返回结构化诊断（已脱敏） |
| GET | `/api/diagnose/stream?sessionId=&question=` | OBSERVER+ | 诊断 SSE；整段生成后统一脱敏一次性发送 |
| GET | `/api/handbook/ask?question=` | OBSERVER+ | 手册问答（RAG，纯文本回答，标注章节） |
| GET | `/api/handbook/qa?question=` | OBSERVER+ | 手册问答（返回回答 + 引用片段数组，不编造引用） |
| POST | `/api/memory` | ADMIN | 长期记忆手动写入（调试用） |
| GET | `/api/memory?userId=&agentId=&key=` | OBSERVER+ | 按 key 查询当前生效的长期记忆（调试用） |
| GET | `/api/memory/history?userId=&agentId=&key=` | OBSERVER+ | 某条长期记忆的版本历史 |

### 8.2 任务与人工解锁（主工程 11 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/tasks` | OPERATOR+ | 提单，body `{userId?, targetUsername, problem}`；创建任务并生成计划 |
| POST | `/api/tasks/{id}/execute` | OPERATOR+ | 执行任务（按计划逐步取证，遇人工步挂起） |
| POST | `/api/tasks/{id}/resume` | OPERATOR+ | 人工处理回执，触发复查验收与收尾 |
| GET | `/api/tasks` | OBSERVER+ | 任务列表，参数 `userId?`、`status?`、`assignee?`、`only_waiting?`（默认 false） |
| GET | `/api/tasks/{id}` | OBSERVER+ | 任务详情：状态、步骤证据链、脱敏、可信度、SLA |
| POST | `/api/tasks/{id}/claim` | OPERATOR+ | 认领任务（规则见 TaskCollaborationService） |
| POST | `/api/tasks/{id}/assign` | OPERATOR+ | 转派，body `{assignee, reason}`（理由必填） |
| GET | `/api/tasks/assignees` | OPERATOR+ | 可转派候选人（启用的 OPERATOR/ADMIN） |
| GET | `/api/tasks/{id}/notes` | OBSERVER+ | 任务备注列表（按角色脱敏） |
| POST | `/api/tasks/{id}/notes` | OPERATOR+ | 添加备注，body `{content}`（1~1000 字） |
| POST | `/api/admin/unlock?username=&reason?` | OPERATOR+ | 管理员解锁账号，转发 auth-service 的 `/api/admin/unlock` |

### 8.3 事件（主工程 6 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/events/login-failed` | 内部 | auth-service 投递登录失败事件（`X-Internal-Key`），按 `eventId` 去重并规则建单/忽略 |
| GET | `/api/events` | OBSERVER+ | 事件列表，参数 `username?`、`status?`、`limit?`（默认 10） |
| GET | `/api/events/{eventId}` | OBSERVER+ | 按事件 ID 查询处理状态与关联任务 |
| GET | `/api/events/stats` | OBSERVER+ | 事件可靠性统计（总数、RECEIVED、TASK_CREATED、IGNORED、CREATE_FAILED、近一小时） |
| POST | `/api/events/{eventId}/reprocess` | OPERATOR+ | 单事件人工重处理 |
| POST | `/api/events/reprocess` | 内部 | 批量重扫未处理事件（幂等，`X-Internal-Key`） |

### 8.4 模型配置（主工程 9 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/model-configs` | OBSERVER+ | 模型配置列表（Key 只回掩码，不回密文/明文） |
| POST | `/api/model-configs` | ADMIN | 新增配置（Key 必填，加密入库，默认不启用） |
| PUT | `/api/model-configs/{id}` | ADMIN | 编辑配置（`api_key` 留空保持原 key，版本号递增） |
| DELETE | `/api/model-configs/{id}` | ADMIN | 删除配置（当前生效配置返回 409） |
| POST | `/api/model-configs/{id}/clone` | ADMIN | 克隆配置（后端原样复制密文，不接触明文） |
| POST | `/api/model-configs/{id}/test` | ADMIN | 测试连接（返回 `success/latency_ms/message`） |
| POST | `/api/model-configs/{id}/activate` | ADMIN | 设为当前（先测试连接，失败 409 不切换；写切换历史） |
| GET | `/api/model-configs/switch-history` | OBSERVER+ | 切换历史（倒序，含前后配置、操作人、原因、时间） |
| POST | `/api/model-configs/rollback` | ADMIN | 回滚到最近一次切换前的配置（同样测试连接并写历史） |

### 8.5 运行质量监控（主工程 1 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/metrics/overview?range=24h\|7d\|all` | OBSERVER+ | 运行质量总览：15 项指标（含分子/分母/口径/来源表）、4 组业务分布 + 模型绑定统计、趋势；非法 range 返回 400 `INVALID_RANGE` |

### 8.6 控制台（主工程 16 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/console/login` | 公开 | 控制台登录，body `{username,password}`；成功返回 token 与用户信息，失败 401 `INVALID_CREDENTIALS` |
| POST | `/api/console/logout` | OBSERVER+ | 注销当前会话（同 token 后续请求 401） |
| GET | `/api/console/me` | OBSERVER+ | 当前登录用户与角色（不含 token） |
| GET | `/api/console/users` | ADMIN | 控制台用户列表（不含密码哈希） |
| POST | `/api/console/users` | ADMIN | 新建用户，body `{username,password,role}` |
| PUT | `/api/console/users/{id}/role` | ADMIN | 修改角色，body `{role}` |
| POST | `/api/console/users/{id}/disable` | ADMIN | 禁用用户并删除其全部会话 |
| POST | `/api/console/users/{id}/enable` | ADMIN | 启用用户 |
| POST | `/api/console/users/{id}/reset-password` | ADMIN | 重置密码，body `{password}`，并删除其全部会话 |
| GET | `/api/console/audit-logs` | OPERATOR+ | 审计查询，参数 `operator?`、`action?`、`from?`、`to?`、`page?`、`size?`；OPERATOR 仅可查本人，ADMIN 可查全部 |
| POST | `/api/console/auth/register` | OPERATOR+ | 登录测试台代理：转发 auth `/api/auth/register` |
| POST | `/api/console/auth/login` | OPERATOR+ | 登录测试台代理：转发 auth `/api/auth/login` |
| POST | `/api/console/auth/change-password` | OPERATOR+ | 登录测试台代理：转发 auth `/api/auth/change-password` |
| POST | `/api/console/auth/expire-token?username=` | OPERATOR+ | 登录测试台代理：令业务账号最新令牌过期（转发 auth `/api/admin/expire-token`） |
| GET | `/api/console/auth/me` | OBSERVER+ | 业务账号令牌校验（业务 token 放 `X-LoginLab-Token` 请求头，转发 auth `/api/auth/me`） |
| GET | `/api/console/auth/probe` | 公开 | auth-service 只读探活（返回 `alive/detail`） |

### 8.7 auth-service 登录系统（8082，10 个）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/auth/register` | 公开 | 注册，body `{username,password}`；重复/空值返回 `success:false`（HTTP 200） |
| POST | `/api/auth/login` | 公开 | 登录，body `{username,password}`；返回 `{success, failReason, traceId, token?}`，失败也可能 200+`success:false` |
| GET | `/api/auth/me` | Bearer | 令牌校验；成功 200，无效/过期 401（`failReason` 为 `TOKEN_INVALID` / `TOKEN_EXPIRED`，过期会留痕并发事件） |
| POST | `/api/auth/change-password` | 公开 | 改密，body `{username, oldPassword, newPassword}`，业务失败 200+`success:false` |
| POST | `/api/admin/unlock?username=` | 公开（演示） | 解锁账号：状态回 NORMAL、失败计数清零 |
| POST | `/api/admin/disable?username=` | 公开（演示） | 禁用账号 |
| POST | `/api/admin/enable?username=` | 公开（演示） | 启用账号 |
| POST | `/api/admin/expire-token?username=` | 公开（演示） | 令该账号最新令牌立即过期 |
| GET | `/internal/accounts/{username}` | 内部 | 账号视图（found/status/passwordExpired/accountExpired/tokenExpired），需 `X-Internal-Key` |
| GET | `/internal/accounts/{username}/login-records?limit=` | 内部 | 最近登录记录（默认 limit=10），需 `X-Internal-Key` |

> auth-service `/api/admin/*` 为本地演示约定不做管理员鉴权，仅应部署在本机/受信网络；生产接入时需补充鉴权。

---

## 九、目录结构

```text
login-diagnosis-agent/
├── auth-service/                 # 登录系统服务（8082，库 auth_demo）
│   ├── Dockerfile                # auth-service 多阶段构建（Maven → JRE）
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/lin/authservice/
│       │   ├── controller/       # AuthController / AdminController / InternalController
│       │   ├── service/          # AuthService、LoginEventSender（outbox 定时投递）
│       │   ├── mapper/           # MyBatis Mapper
│       │   └── model/
│       └── resources/            # application.yml、schema.sql、mapper/*.xml
├── mcp-server/                   # 独立 MCP Server（stdio），打包为 fat jar；仅问答/诊断线使用
│   ├── pom.xml
│   └── src/main/java/com/lin/mcpserver/LoginMcpServer.java
├── src/main/                     # 主工程 Agent（8081，库 login_agent）
│   ├── java/com/lin/logindiagnosis/
│   │   ├── agent/                # 诊断/手册/主管 Agent、StepJudge、Planner、Verifier、MemoryExtractor
│   │   ├── config/               # LlmConfig、McpConfig、RagConfig 等
│   │   ├── console/              # 控制台鉴权、RBAC、用户、审计、脱敏、auth 代理
│   │   ├── controller/           # 任务、事件、问答、模型配置、指标、健康检查
│   │   ├── mapper/               # MyBatis Mapper 接口
│   │   ├── memory/               # 对话快照、摘要记忆、长期记忆、通知编排
│   │   ├── modelconfig/          # 模型配置、AES-GCM 密钥加解密、运行绑定
│   │   ├── observe/              # Langfuse 可选观测
│   │   ├── playbook/             # 内置剧本（ACCOUNT_LOCKED / TOKEN_EXPIRED / PASSWORD_EXPIRED）
│   │   ├── rag/                  # 关键词检索器
│   │   ├── runtime/              # Harness：ToolRegistry、PolicyGuard、ExecutionBudget、TaskContract
│   │   ├── service/              # 事件处理、指标统计、auth 客户端、手册问答
│   │   ├── task/                 # 任务执行/协作、SLA、护栏、证据可信度
│   │   ├── tool/                 # 账号/登录记录/记忆/邮件工具
│   │   └── context/              # 请求上下文（userId 隔离）
│   └── resources/
│       ├── application.properties / application.yml
│       ├── schema.sql            # login_agent 全部表
│       └── mapper/*.xml          # 全部 SQL（含 MetricsMapper.xml）
├── frontend/                     # Vue 3 + Vite 控制台（5173；容器内由 Nginx 托管并反代 /agent-api）
│   ├── Dockerfile                # Node 构建 → Nginx 运行
│   ├── nginx.conf                # 静态资源 + /agent-api 反代 + history 路由回退
│   └── src/
│       ├── views/                # 登录、测试台、任务看板、问答、事件流、监控、模型设置、用户、审计
│       ├── components/           # 任务详情、事件抽屉、指标卡、分布条、趋势图、脱敏文本等
│       ├── api/                  # fetch 封装与接口
│       ├── auth/                 # 控制台会话与角色
│       ├── router/               # 路由与权限守卫
│       ├── utils/                # 时间/状态文案/数字格式化
│       └── types.ts
├── docs/
│   ├── 启动与演示手册.md         # 5 分钟演示脚本与排障
│   ├── 路线图三期收口记录.md     # 三期历史收口记录（历史材料，部分口径以当前代码/README 为准）
│   ├── images/                   # README 截图
│   └── agents/                   # 仓库协作约定文档
├── docker/                       # MySQL 首次初始化脚本（同时建 login_agent 与 auth_demo 两库）
├── .env.example                  # 全栈环境变量模板（cp 成 .env 后填 4 个必填项；真实 .env 不入库）
├── docker-compose.yml            # 全栈编排：mysql / auth / app / frontend（见第六、七节）
├── Dockerfile                    # 主工程 + MCP Server 多阶段构建（运行镜像内置两个 jar）
├── .dockerignore                 # 主工程构建上下文排除项
├── pom.xml / mvnw / mvnw.cmd
└── README.md
```

---

## 十、数据表清单

### 主工程库 `login_agent`（13 张，`src/main/resources/schema.sql` 自动创建）

| 表 | 作用 |
|---|---|
| `login_event` | 登录失败事件（去重、处理状态、关联任务；`is_merged` / `reprocess_allowed` 是查询 SQL 计算出的标记，不是表列） |
| `investigation_task` | 排查任务（状态、目标用户、计划来源、模型绑定、负责人、`waiting_since` 等） |
| `investigation_step` | 任务步骤（seq、工具、动作、期望证据、证据原文、finding、状态） |
| `task_note` | 工单备注 |
| `tool_audit` | 工具调用审计（工具名、状态、耗时、出参大小） |
| `audit_log` | 控制台与系统动作审计（含 `GUARDRAIL_OVERRIDE`、`ACCESS_DENIED`、`SENSITIVE_VIEW` 等） |
| `sys_user` / `sys_session` | 控制台账号（BCrypt）与会话 |
| `model_config` | 对话模型配置（密文 Key、掩码、版本、是否生效） |
| `model_switch_history` | 模型切换/回滚历史 |
| `chat_memory_snapshot` | 对话快照（版本化） |
| `agent_memory` | 结构化长期记忆（ACTIVE / SUPERSEDED 版本流转） |
| `email_log` | 通知邮件发送日志（含防重状态） |

### auth-service 库 `auth_demo`（4 张，`auth-service/src/main/resources/schema.sql` 自动创建）

| 表 | 作用 |
|---|---|
| `auth_account` | 业务账号（状态、失败计数、锁定截止、密码/账号过期时间） |
| `auth_login_record` | 每次登录/令牌校验记录（成功与否、原因码、trace、token_id、IP） |
| `auth_token` | 登录签发的令牌（有效期） |
| `login_event_outbox` | 待投递登录事件（PENDING / DELIVERED / DEAD、重试次数、最后错误） |

---

## 十一、关键设计决策

1. **为什么事件用 outbox**：锁定状态、失败计数、登录记录与事件必须在同一事务里同生共死，不能出现“已锁定但没事件”或“有事件但没记录”；投递与登录主流程解耦，Agent 不可用时只重试不阻塞登录；接收端按 `event_id` 幂等去重，重复投递不会重复建单。
2. **为什么需要剧本 + 确定性护栏**：诊断类 LLM 容易把“看起来合理”当证据或擅自跳过步骤；剧本提供固定取证路径，`StepJudge` 基于本步证据决定继续/收束，`PlaybookEvidenceGuard` 以证据原文核对 finding 与最终结论，覆盖时落 `audit_log` 可追溯，不靠模型自觉。
3. **为什么 Embedding 不随模型切换**：手册向量库与记忆向量在同一次启动内构建，切换对话模型不应改变向量空间；若切换 embedding 会导致既有索引失配，因此只热切换对话模型，embedding 固定为 `embedding-3`。
4. **脱敏口径**：脱敏在后端统一出口执行（任务详情、事件、审计、问答、SSE），前端不作为安全边界；OBSERVER 看掩码，OPERATOR+ 可看业务原文但 secret 类字段仍打码；角色查看敏感内容会记 `SENSITIVE_VIEW` 审计。
5. **监控指标 SQL-only 与空数据规则**：所有指标由 `MetricsMapper.xml` 聚合查询产生，接口返回分子/分母/口径/来源表，前端只格式化展示；无样本返回 `available:false` + `value:null` + `reason=NO_DATA`，模型调用指标返回 `NOT_STORED`，避免把“没有数据”渲染成 0%。
6. **SLA 与等待时长**：由后端根据 `waiting_since` 计算 `waiting_seconds` 与 `sla_level`（NORMAL / NEAR / OVERDUE），阈值可配；监控页复用同一 `TaskSlaPolicy` 阈值。
7. **权限默认拒绝**：控制台拦截器对白名单外所有 `/api/**` 强制校验 token；未标注 `@RequireRole` 的接口直接拒绝，越权写审计，前端按钮禁用仅作体验优化。

---

## 十二、已知局限与未实测（如实列出）

- **模型调用指标未落库**：模型调用失败率、平均延迟本地未记录，监控页两项固定 `NOT_STORED`；仅在配置了 Langfuse 时可由外部观测查看。
- **护栏历史不回填**：`GUARDRAIL_OVERRIDE` 审计从五期上线后开始记录，历史任务不回填；`CONCLUSION_BLOCK` 分支代码存在但五期自测未真实触发（仅触发 `STEP_FINDING_OVERRIDE`）。
- **StepJudge 的 `REPLACE_NEXT` / `REPLAN` / `INSERT_STEP` 分支**：`TaskExecutor` 中有落地代码，但未作为本轮已验证能力宣传，近期自测未逐一覆盖。
- **诊断时长口径代理**：平均诊断时长使用 `CONCLUDED` 任务的 `updated_at - created_at`，`updated_at` 只是结论时间的近似（转派、认领、备注等更新也可能刷新 `updated_at`），接口口径说明已注明。
- **时间显示挂账**：任务详情/看板时间字段由后端序列化为 UTC，前端按原样展示未做时区换算（比本地时间少 8 小时）；事件列表返回数据库本地时间，两者展示口径不一致，页面已标注。
- **RAG 引用与上下文可能不完全一致**：`/api/handbook/qa` 的引用由同一组检索器再次检索去重得到，顺序/取舍可能与注入回答的最终上下文略有差异。
- **SSE 非逐 token 推送**：`/api/diagnose/stream` 为整段生成后脱敏一次发送，实时性有限。
- **通知邮件局限**：`spring.mail.username` 为硬编码个人邮箱；`QQ_EMAIL_USERNAME` 实际存授权码（命名易误解）；仅在结论包含“锁定”且长期记忆有 `notify_email` 时尝试发送，发送失败只记日志。
- **任务线与 MCP 分工**：任务执行使用本地 Harness 工具 Handler（经 `AuthInternalClient` 调 auth），不经过 MCP；只有问答/诊断线 `DiagnosisAgent` 通过 MCP Server 查证。
- **容器化后仍保留的挂账**：`auth-service` 的 `/api/admin/*` 在容器内同样无鉴权，只应部署在可信网络；`mysql` 的 `3307` 与 `auth` 的 `8082` 调试口仅绑定 `127.0.0.1`，生产不要暴露；未在容器内验证邮件发送与 Langfuse 上报（测试未配置这两项）；镜像中仍以 `root` 账号连库（与源码默认口径一致，最小权限账号未做）。
- **auth-service 管理接口无鉴权**：`/api/admin/*` 为本地演示设计；生产需加鉴权。内部接口密钥默认 `dev-internal-key`，生产必须覆盖 `EVENTS_INTERNAL_KEY`（同时注入 auth 的 `INTERNAL_API_KEY`，两处必须同值）。
- **源码内本地默认口令**：`application.properties` 与 auth `application.yml` 仍保留本地开发默认 `root/root`；容器路径已由 `.env` 的 `MYSQL_ROOT_PASSWORD` 一个变量统一覆盖三处，生产/非默认环境必须用环境变量注入。
- **索引与性能**：监控聚合、事件去重等查询未新增索引，全量大数据量下性能未压测。
- **测试覆盖**：仓库仅保留 Spring Boot 上下文加载测试；旧 `FakeDataStore` 时期的评测数据（如“10 条评测 10/10”）不代表当前真实数据链路质量，已不作为能力宣传。

---

## 十三、安全提醒

- 真实 API Key、生产数据库口令、控制台密码一律不入库、不截图、不写进文档；本 README 与演示手册只出现占位符。代码内保留的本地开发默认值（如 `application.properties` 的本地 MySQL `root/root`、默认内部密钥 `dev-internal-key`）仅用于本机演示；容器路径全部由 `.env` 注入（`MYSQL_ROOT_PASSWORD` 一个变量同时喂给 mysql / app / auth），**部署前必须全部替换 `.env.example` 里的占位符**。
- 首次启动务必设置强 `CONSOLE_ADMIN_PASSWORD`，`MODEL_CONFIG_MASTER_KEY` 妥善保管（丢失后已有密文 Key 无法解密，需要重新录入）。
- `docker compose` 会自动读取仓库根目录 `.env` 做变量替换；`.env` 已被 `.gitignore` 忽略，不要提交，也不要入库；`.env.example` 只放占位符、示例默认值与生成命令，不进真实密钥（`EVENTS_INTERNAL_KEY` 的 `dev-internal-key` 仅为本地示例默认值，生产必须替换）。
- 前端控制台默认只在本机 `localhost` 开发使用；对外部署时应将前端代理到主工程并置于可信网络/反向代理之后。
- 截图与演示前请确认画面不含密码、token、明文 Key、真实敏感账号数据。

---

## 十四、文档索引

- [`docs/启动与演示手册.md`](docs/启动与演示手册.md)：5 分钟演示脚本、逐步预期画面、话术要点与排障。
- [`docs/路线图三期收口记录.md`](docs/路线图三期收口记录.md)：三期历史收口记录（历史材料）。
- `docs/agents/`：仓库协作约定文档。
