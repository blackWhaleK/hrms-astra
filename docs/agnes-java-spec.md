# HRMS Astra：企业级多业务系统受控 Agent 运行时规格说明书（v1.5 多业务系统扩展层 astra-extend、招聘简历扩展与按场景独立端点 MCP 服务版）

> **参考开源项目**：[`AgnesAI-Labs/agnes-harness`](https://github.com/AgnesAI-Labs/agnes-harness)（TypeScript，Apache-2.0）
> **目标业务域**：自研人力资源管理系统（HRMS）、招聘系统（Recruit）及企业内部多业务系统的智能对话与受控业务办理平台
> **技术基线**：JDK 17 + Spring Boot 3.5.9 + Spring AI 1.1.2（含官方 MCP Server WebMVC） + GaussDB 505（集中式 `A` 模式 / 本地 openGauss 5.1） + Redis 6.2.20 + Elasticsearch 7.x（Spring Data Elasticsearch Template，支持无 Embedding 纯 BM25 与混合检索双模式） + 双模型网关热切换（DeepSeek / 内网 `xzAiGateway`） + Vue 3 + Kubernetes
> **文档状态**：v1.5（在 v1.4 基础上完成两项核心演进：1. 将原 `astra-hr` 模块升级重命名为多业务系统扩展层 `astra-extend`，新增并列包 `com.company.hrms.astra.recruit` 招聘系统扩展与“查询近一个月简历”工具 `recruit_recent_resumes`；2. 将管理后台与工作台中的“助手（Agent）”业务概念统一升级为“**场景**（xxx场景）”，并将 `astra-mcp` 从全局工具级暴露重构为**按场景独立端点暴露 `POST /mcp/{agentId}` + 纯场景级暴露开关**，底层 `agents / agent_id` 表结构保持兼容）

---

## 版本演进记录

| 版本 | 核心变更内容 |
| --- | --- |
| v0.1 ~ v0.3 | 确立源项目内核移植边界；锁定 JDK 17 + Boot 3.5 + Spring AI、关系型数据库、ES 7.x、K8s、HRMS 模拟与适配、审批组与 90 天保留期 |
| v1.0 | 收敛 `rlzy_id` 免登录直传模型、补齐完整 SQL DDL、K8s 跨副本 SSE 推送、L4 薪酬加密隔离与试点方案 |
| v1.1 | 1. **新增三阶双层插件体系**：`AstraPlugin` 代码插件包 + 版本化 `Skill` 技能包 + **后台零代码声明式 HTTP API 工具**；<br>2. **新增全链路版本控制与“回合级锁定、新回合升级”机制**；<br>3. **二次核对 `agnes-harness` 源码补齐 7 项关键机制**：`op.state` 程序计数器、`inbox` 安全边界消息入队、`uncertain-effect-fence`、`verifierT0`、写工具参数错误粘性熔断、连续重复调用提醒、分段式 System Prompt 组装与单步推理请求留痕 |
| v1.2 | 1. **GaussDB 505（集中式 `A` 模式）深度适配**：存储模块重命名为 `astra-store-db`，使用华为 `gaussdbjdbc` 驱动（本地采用 `enmotech/opengauss-lite:5.1.0` `A` 模式镜像）；移除 Flyway，改为幂等基线 SQL 脚本与 `astra.db.init-schema` 开关；**全库严禁物理外键（移除全部 `REFERENCES` 与 `ON DELETE CASCADE`）**；彻底消除 `ON CONFLICT`、`JSONB` 运算符、PG 数组、`A` 模式空串转 `NULL` 及 `DATE` 带时分秒等方言隐患；<br>2. **Redis 跨副本实时广播**：移除 PG `LISTEN/NOTIFY`，改用内网标配 `spring-boot-starter-data-redis`（`StringRedisTemplate` + `RedisMessageListenerContainer`）实现跨 Pod SSE 推送与审批唤醒；<br>3. **Spring Data Elasticsearch Template 统一调用**：`astra-search-es7` 改用官方 `spring-boot-starter-data-elasticsearch` 的 `ElasticsearchOperations` / `ElasticsearchTemplate`（配置 `compatible-with=7` 协议头兼容内网 ES 7.x） |
| v1.3 | 1. **Redis 版本对齐 `6.2.20` 与双环境配置切换**：本地 Compose 锁定 `redis:6.2.20-alpine`；建立 `application-local.yml`（本地调试）与 `application-intranet.yml`（公司内网 GaussDB `xxx.x.x.xx:8000` / ES `xxx.x.x.xx:9200` Basic Auth / Redis `xxx.x.x.xx:6379` `db=11`）双 Profile 一键切换机制；<br>2. **无 Embedding 接口下的 ES 7.x 原生增强 BM25 模式**：新增 `astra.es7.retrieval-mode: bm25 \| hybrid`，内网默认 `bm25` 模式彻底解耦远程 Embedding 接口依赖，依靠“大模型检索词改写 + ES 7 权限前置过滤 + 多字段权重 BM25 与 `match_phrase` 短语加权”直接完成制度检索，后续开通 Embedding 可一键切回 `hybrid`；<br>3. **公司内智能网关（`xzAiGateway` V1.6）接入与双模型页面热切**：支持 `/xzgateway/api/v1/chat` 协议、15 个公司内公共请求头、独立 `HttpClient` SSL 证书校验跳过，并与外网 DeepSeek 模型共管于多模型注册表，支持 Web 页面一键切换（回合级锁定，新回合生效） |
| v1.4 | 1. **新增 `astra-mcp` 受控 MCP Server 模块**：引入 Spring AI 官方 `spring-ai-starter-mcp-server-webmvc`，对外暴露无状态 Streamable HTTP 端点，复用 `X-Rlzy-Id` / `rlzy_id` 免登录身份识别；<br>2. **动态发现与 L4 守卫**：支持管理后台动态暴露控制，L4 工资条强制守住零明文红线；<br>3. **分层记账与写操作异步审批闭环**：只读 MCP 调用写入轻量脱敏表 `mcp_call_audits`（纳入 90 天保留清理）；写操作自动创建 `loop_id = 'astra.mcp'` 专属账本会话（零外部大模型依赖）返回 `PENDING_APPROVAL`，并提供内置只读 MCP 工具 `astra_approval_status_get` 轮询审批进度与最终回执 |
| **v1.5（当前）** | 1. **`astra-hr` 升级为多业务系统扩展层 `astra-extend` 并新增招聘系统扩展（`recruit`）**：Maven 子模块重命名为 `astra-extend`，在 `com.company.hrms.astra.hr` 同级新增 `com.company.hrms.astra.recruit`（含 `model / gateway / plugin / config` 分层），支持 `astra.recruit.mode: mock \| http`（`mock` 模式采用纯内存确定性模拟简历数据，不新增模拟数据库表；`http` 模式预留对接真实招聘系统 API），提供 `recruit.resume` 插件与 **`recruit_recent_resumes`（查询近一个月简历）** 工具（极简可选 `keyword` 入参、上海时区固定近 30 天时间窗、`MANAGER / HRBP / ADMIN` 角色与部门范围隔离、候选人手机号脱敏）；<br>2. **“助手”概念统一升级为“xxx场景”**：界面文案（管理后台“场景编排”、对话场景选择、审批与用量标签）及预置名称全面统一为“场景”（`员工自助场景`、`部门经理场景`、`HRBP 专员场景` 及新增 `招聘管理场景` `recruit-talent`，支持存量未手工改名的旧出厂名称启动幂等平滑升级；对话消息流中 AI 回复者角色仍称“助手”），底层数据库 `agents / agent_id` 与 `/api/v1/admin/agents` 保持兼容；<br>3. **MCP 按场景独立端点暴露（`POST /mcp/{agentId}`）与纯场景级开关**：移除原全局混杂暴露模式，将暴露表收敛为场景级 `mcp_scene_exposures(agent_id)`（`mcp_call_audits` 增加 `agent_id` 列）；每个开启 MCP 暴露的场景拥有独立无状态 Streamable HTTP URL **`POST /mcp/{agentId}`**，仅披露该场景当前生效版本（`active_revision`）绑定的工具集（工具增减统一在“场景编排”中维护并版本化），写操作审批会话直接绑定所属场景 `agent_id`（复用该场景审批路由规则），轮询回执按“本人 + 本场景”双重隔离 |

---

## 目录

1. [项目定位与全部锁定决策](#1-项目定位与全部锁定决策)
2. [Agnes Harness 二次源码核对与取舍全景](#2-agnes-harness-二次源码核对与取舍全景)
3. [总体架构与 Maven 模块划分](#3-总体架构与-maven-模块划分)
4. [技术栈与 Spring AI 严格使用边界](#4-技术栈与-spring-ai-严格使用边界)
5. [核心状态机与防呆机制（Ledger / OpState / Inbox / Effect / Fence / Hygiene）](#5-核心状态机与防呆机制ledger--opstate--inbox--effect--fence--hygiene)
6. [插件体系、提示词与会话工具集版本控制](#6-插件体系提示词与会话工具集版本控制)
7. [身份传递与纵深安全模型（`rlzy_id` 免登录直传）](#7-身份传递与纵深安全模型rlzy_id-免登录直传)
8. [多业务系统扩展域（HRMS + Recruit 招聘）、预置场景与网关适配规范](#8-多业务系统扩展域hrms--recruit-招聘预置场景与网关适配规范)
9. [HR 制度检索设计（Elasticsearch 7.x + 通用 Embedding）](#9-hr-制度检索设计elasticsearch-7x--通用-embedding)
10. [审批组与人工协同工作流（后台可配）](#10-审批组与人工协同工作流后台可配)
11. [GaussDB 完整 Schema（无外键）与 3 个月数据保留机制](#11-gaussdb-完整-schema无外键与-3-个月数据保留机制)
12. [REST 与多副本 SSE 接口契约](#12-rest-与多副本-sse-接口契约)
13. [Web 工作台规格设计](#13-web-工作台规格设计)
14. [Kubernetes 生产部署与高可用方案](#14-kubernetes-生产部署与高可用方案)
15. [异常恢复矩阵与测试验收标准](#15-异常恢复矩阵与测试验收标准)
16. [试点上线方案与研发里程碑](#16-试点上线方案与研发里程碑)
17. [附录：配置模板与 `agnes-harness` 源码精确对照表](#17-附录配置模板与-agnes-harness-源码精确对照表)

---

## 1. 项目定位与全部锁定决策

### 1.1 一句话定位
**HRMS Astra** 是脱胎于 `agnes-harness` 状态机内核的 **Java 企业级可插拔、可审计、可恢复 Agent 运行时**，作为公司自研人力资源管理系统（HRMS）的智能对话与受控业务办理平台：
- **大模型（Brain）只负责推理与提议动作**，不持有权限、不直接执行副作用；
- **运行时内核（Harness）掌控身份绑定、插件与工具集版本快照、数据范围裁剪、薪酬加密脱敏、审批组拦截、幂等执行、哈希链记账与故障恢复**。

### 1.2 已锁定决策总表

| 编号 | 决策维度 | 最终结论 | 架构落地方式 |
| --- | --- | --- | --- |
| D1 | 关系型数据库 | **GaussDB 505（集中式，`A` 兼容模式）** | 本地调试使用 `enmotech/opengauss-lite:5.1.0`（`A` 模式）；禁用物理外键、禁用 Flyway、禁用 PG 高版本专属方言，承载事件账本、寄存器投影、分布式会话租约、版本快照、审批组与 Mock HRMS 数据 |
| D2 | 大模型与向量网关 | **双轨模型网关可热切**（DeepSeek OpenAI 协议 + 公司内 `xzAiGateway` 协议） | 外网调试走 Spring AI `OpenAiChatModel`（DeepSeek）；内网走 `XzGatewayModelAdapter`（`/xzgateway/api/v1/chat` + 15 个公共头 + 独立 SSL 证书跳过）；支持前端页面切换按钮与回合级锁定 |
| D3 | 工具执行边界 | **首期仅接业务 API** | 不设本地 Shell/容器沙箱/本地文件工具；支持 Java 代码工具与后台声明式 HTTP API 工具 |
| D4 | 审批机制 | **指定审批组，由管理后台配置** | 后台维护审批组（成员存 `rlzy_id`）及优先级路由规则，写操作挂起等待组内成员或签 |
| D5 | 目标业务系统 | **多业务系统扩展（自研 HRMS + 招聘系统 Recruit 等）** | 扩展层统一收归 `astra-extend` 模块（并列 `hr` 与 `recruit` 子包）：HR 抽象 `HrmsGateway`（持久化 `MockHrmsGateway` + `HttpHrmsGateway`），招聘抽象 `RecruitGateway`（纯内存 `MockRecruitGateway` + `HttpRecruitGateway`） |
| D6 | 用户身份与登录 | **暂不考虑登录；HRMS 直接传递 `rlzy_id`** | `RlzyIdentityFilter` 读取 Header `X-Rlzy-Id` 或参数 `rlzy_id`，下游全程透传 `rlzy_id` |
| D7 | 密码学与数据留存 | **暂不需国密；数据保留 3 个月（90 天）** | `SHA-256` 账本哈希链 + `AES-256-GCM` 薪酬明细加密；定时任务在应用事务内按子表到主表顺序分批清理超 90 天会话数据 |
| D8 | 前端交付形态 | **内置 Web 工作台** | Vue 3 极简少依赖（纯 JS + 原生语义化 CSS，不引入重型 UI 组件库），单包部署，支持独立门户与 HRMS `?embed=1` iframe 嵌入 |
| D9 | 后端技术基线 | **JDK 17 + Spring Boot 3.5.9 + Spring AI 1.1.2** | 有界线程池 + 事件唤醒零驻留；显式关闭 Spring AI 内置工具自动执行循环 |
| D10 | 知识检索存储 | **Elasticsearch 7.x（支持无 Embedding 纯 BM25 与混合双模式）** | 引入 `spring-boot-starter-data-elasticsearch`（`ElasticsearchTemplate` + `compatible-with=7` + Basic Auth）；支持 `retrieval-mode=bm25`（内网无 Embedding 默认，多字段加权 BM25 + 短语加权）与 `hybrid`（`dense_vector` + BM25 + RRF）切换 |
| D11 | 插件与扩展机制 | **代码插件 + 版本化 Skill + 声明式 HTTP 工具** | 研发可按 `AstraPlugin` 模块扩展；管理员可在后台零代码配置新 HRMS HTTP 接口工具与业务 SOP |
| D12 | 版本控制与锁定 | **不可变版本发布 + 新回合自动平滑升级** | 提示词、工具集、Skill 均带版本号支持回滚；运行中及 `PARKED` 回合锁定原版本，`IDLE` 开启新回合时自动切换至最新发布版 |
| D13 | 运行基础设施 | **Kubernetes 多副本 + Redis 6.2.20 + 双 Profile 配置** | GaussDB `writer_leases` 租约锁保证单会话单写者 + Redis `6.2.20` Pub/Sub（`StringRedisTemplate`，支持密码与指定 `database`）跨 Pod 广播；`local` / `intranet` 双配置文件一键切换 |
| D14 | 对外 MCP Server 赋能 | **按场景独立无状态端点（`POST /mcp/{agentId}`）+ 后台纯场景级开关 + 分层记账 + 写操作异步审批闭环** | `astra-mcp` 模块引入 `spring-ai-starter-mcp-server-webmvc`；复用 `X-Rlzy-Id` / `rlzy_id` 免登录身份识别；管理后台按**场景（`agent_id`）**开关 MCP 暴露（默认关闭），开启后通过专属 URL `/mcp/{agentId}` 仅暴露该场景当前 `active_revision` 绑定的工具集；只读调用写 `mcp_call_audits`（含 `agent_id`），写操作创建 `agent_id={agentId}` 且 `loop_id='astra.mcp'` 的专属账本会话返回 `PENDING_APPROVAL` 并由内置 `astra_approval_status_get` 按本人+本场景轮询回执 |

---

## 2. Agnes Harness 二次源码核对与取舍全景

为避免遗漏 `agnes-harness` 在真实生产与公开基准（Agents' Last Exam）中打磨出的关键工程细节，我们对原仓库 `core`、`core-common`、`core-ledger`、`core-effects`、`extension-api`、`base` 进行了二次逐文件核查：

### 2.1 二次核查补齐的 7 项核心机制（修正早期草案偏差）

| # | 原项目机制与源码锚点 | 早期草案遗漏/偏差 | v1.1 补齐与修正方案 |
| --- | --- | --- | --- |
| 1 | **`op.state` 程序计数器寄存器**<br>(`core-common/src/step/op-state.ts`, `state-ownership.md` A2) | 误以为仅靠折叠 `openTurn/openStep` 就能驱动无状态 Loop，漏掉了同一批次多工具调用各自的进度状态与取消标志 | 在 `registers` 中正式引入 `op.state` 推进器（记录当前 `phase`、批次内每个 `toolUseId` 的状态、绑定修订号 `pinnedAgentRev`、取消请求 `control`），每次无业务事件的纯状态跃迁写入 `x/core/op-mark`，冷恢复执行 `verifyOpCells` 对齐校验 |
| 2 | **`inbox` 收件箱寄存器与安全边界出队**<br>(`core/src/step/inbox.ts`, `loop-default`) | `POST /messages` 直接往账本追加 `user/message`，若回合正在执行工具或挂起时用户追发消息，会破坏 OpenAI `assistant(tool_calls) -> tool` 严格相邻协议导致 400 报错 | 用户输入统一先入队 `inbox` 寄存器（支持 `prompt`、`steer` 步骤间纠偏、`follow_up` 排队追问），仅由 Loop 在安全的**步骤边界**或**回合边界**原子 `claim` 出队并写入 `user/message` |
| 3 | **未知副作用防重入围栏（Uncertain Effect Fence）**<br>(`core/src/execution/turn/unknown-outcome-fence.ts`) | 只防了“框架层”自动重放未知写操作，没防住“大模型自己”看到超时报错后在下一步再次调用同一个写工具 | 引入 `x/core/uncertain-effect-fence`：一旦非只读工具结果未知，自动锁定 `(toolName, argsHash)`；在人工对账完结或关联只读核验工具（`verifiesTools`）确认前，模型再次发起同参写调用由 `ToolGate` 直接拦截返回 `E_VERIFICATION_REQUIRED` |
| 4 | **循环卫生三件套（Loop Hygiene）**<br>(`loop-hygiene/src/verifier.ts`, `repeat-reminder.ts`, `tool-argument-recovery.ts`) | 早期将 Verifier 简单设为无条件 `pass`，且未区分只读/写工具的参数错误熔断策略 | 1. **写工具参数粘性熔断**：非只读工具单回合参数校验连续失败达上限（默认 2 次）则本回合粘性禁用该工具，只读工具永不禁用；<br>2. **重复调用温和提醒**：连续 3/5/8 次同参同结果（抹除时间差异）自动追加 `[Repeat reminder]`；<br>3. **零成本 T0 停止门**：拦截 `tool_call_as_text`（把工具 JSON 当正文输出）与 `output_truncated` |
| 5 | **System Prompt 有序分段组装与请求留痕**<br>(`core/src/request/to-provider.ts`, `docs/guide/system-prompt-trace.md`) | 将 System Prompt 视为单一字符串，动态时间/用户信息混在开头会击穿大模型网关 Prefix KV Cache，且缺少单步审计对比 | 采用有序命名 `PromptSection[]`（固定安全底线 -> 锁定的 Agent 人设 -> 插件与静态 Skill -> 尾部动态运行时上下文），`request/header` 记录各段哈希、`promptPrefixHash` 与 `toolSchemaHash`，Trace 界面支持单步请求检视与前后对比 |
| 6 | **按需工具与技能披露（Deferred Disclosure）**<br>(`extension-api/src/tool.ts`, `tool-disclosure.ts`) | 所有已启用工具和全部 Skill 正文在每轮请求全量塞入 Prompt，未来扩展多插件后浪费 Token 且稀释注意力 | 支持工具配置 `deferLoading: false | true | AUTO`（超过 15 个工具时低频工具仅列名称摘要，由内置 `tool_describe` 展开）及 Skill 目录索引 + `skill_load` 按需加载正文 |
| 7 | **输出体积守卫与不可信数据信封隔离**<br>(`tool.ts` `DEFAULT_OUTPUT_MAX_BYTES`, `derive.ts`) | 未明确工具超大返回裁剪与防注入包裹格式 | 工具返回文本超 `32KB` 自动截断；`UNTRUSTED` 工具结果投影给模型时统一包裹 `<untrusted_data source="tool:...">` 标签并清洗保留控制指令头 |

### 2.2 完整取舍矩阵（最终定稿）

| 原项目能力域 | HRMS Astra 方案 | 决策说明 |
| --- | --- | --- |
| 事件账本、JCS 哈希链、Reducer、`op.state`、`inbox` | **完整保留** | 状态一致性、断线续传与多副本故障接管的核心基石 |
| Effect 三明治、幂等恢复、未知结果围栏、审批决策状态机 | **完整保留并企业化** | 单人审批升级为后台可配的**审批组**，结合自研 HRMS 幂等查单 |
| Loop Hygiene（T0 校验器、重复提醒、写参数粘性熔断） | **完整保留** | 零额外大模型成本显著提升国产/开源模型工具调用稳定性 |
| Plugin Ladder（工具 / Skill / Prompt / Bundle） | **重构为 Java 双层插件 + 声明式 HTTP 工具** | 既有强类型 `AstraPlugin` 模块扩展，又支持后台零代码热配 HTTP 工具与版本化 Skill |
| Session Code Generation Pin（进程内多代际 JS 代码并存） | **调整为“配置版本快照回合级锁定 + 新回合自动升级”** | 契合服务端多副本部署：进行中/待审批回合锁定启动时的配置快照，空闲会话开启新回合自动平滑升级至最新版 |
| 本地守护进程、CLI/TUI、文件锁、SQLite | **替换为 K8s 无状态多副本 + GaussDB + Redis** | GaussDB 数据库租约锁 + Redis Pub/Sub（`StringRedisTemplate`）跨节点实时总线 |
| 命令行执行（`exec`）、Seatbelt 沙箱、本地文件读写、MHS 硬件协议、Computer Use、语音、Agent 自写代码插件 | **明确舍弃** | 首期聚焦纯粹的企业 HR 业务 API 与知识库场景，消除宿主机执行风险 |
| 对外 MCP Server（向外部 Agent 按场景暴露受控业务工具） | **v1.4 ~ v1.5 落地（`astra-mcp` 模块）** | 基于按场景隔离的无状态 Streamable HTTP（`POST /mcp/{agentId}`），完整继承 Astra 身份识别、场景角色与 `DataScope`、L4 零明文红线与写操作审批闭环 |
| MCP 客户端（消费外部第三方 MCP Server）、子 Agent（Subagent）、跨会话长期偏好记忆、Sys1 旁路小模型验证 | **预留 SPI，归入后续阶段** | 留好扩展口，不阻塞核心 HR 助手与对外 MCP 服务交付 |

---

## 3. 总体架构与 Maven 模块划分

### 3.1 逻辑分层与数据流架构

```mermaid
flowchart TB
  subgraph Client["接入层"]
    HRMS_Portal["自研 HRMS 门户页面"]
    WebUI["Astra Web 工作台 (Vue 3)\n对话台 / 审批中心 / Trace 检视器 / 插件与版本管理后台"]
    ExtAgent["外部 Agent / 多智能体平台\n(MCP Streamable HTTP 客户端)"]
  end

  subgraph K8s["Kubernetes 集群: astra-server 多副本"]
    Auth["RlzyIdentityFilter\n解析 X-Rlzy-Id / rlzy_id + 5min 身份缓存"]
    API["REST Controllers & SseHub\n(Redis Pub/Sub 跨副本推送)"]
    McpSrv["Astra MCP Server (astra-mcp)\nPOST /mcp/{agentId} 按场景无状态 Streamable HTTP"]
    Runner["SessionRunner\nDB 租约锁 + astra-loop 线程池 + 优雅停机"]
    subgraph Kernel["Astra Core 受控运行时内核"]
      Inbox["Inbox 安全边界入队/出队"]
      Loop["DefaultLoopDriver + op.state 推进器"]
      PromptComp["分段式 SystemPrompt 组装器\n(绑定当前 Turn 锁定的 AgentRevision)"]
      Gate["ToolGate 纵深拦截器\nSchema校验 / 粘性熔断 / DataScope / 未知围栏 / 审批路由"]
      Hygiene["Loop Hygiene\nverifierT0 / 重复提醒 / 32KB 输出守卫 / Compaction"]
    end
    subgraph Ext["双层插件与基础设施适配"]
      CodePlugin["代码插件注册表 (AstraPlugin)\n内置 16 个 HR 工具 + 招聘简历工具"]
      DeclTool["声明式 HTTP 工具执行器\n(后台零代码配置 API 工具)"]
      SkillReg["版本化 Skill 技能加载器"]
      AiAdapter["SpringAiModelAdapter\n(OpenAI 兼容 Chat + Embedding)"]
      EsSearch["Es7PolicySearchService\n(ElasticsearchTemplate: script_score + BM25 + RRF)"]
      HrmsGw["HrmsGateway\n(MockHrmsGateway / HttpHrmsGateway)"]
    end
  end

  subgraph Storage["外部依赖与存储"]
    DB[("GaussDB 505 (集中式 A 模式)\n账本 / op.state / 版本快照 / 审批组")]
    REDIS[("Redis\n跨副本 Pub/Sub 实时通知总线")]
    ES[("Elasticsearch 7.x\nHR 制度混合检索索引")]
    LLM["公司大模型网关\n(/v1/chat/completions & /v1/embeddings)"]
    HRMS_Backend["自研 HRMS 后端 API"]
  end

  HRMS_Portal -->|"透传 rlzy_id"| WebUI
  WebUI -->|"REST + SSE"| Auth --> API --> Runner --> Kernel
  ExtAgent -->|"POST /mcp/{agentId} (X-Rlzy-Id)"| Auth --> McpSrv
  McpSrv -->|"只读校验 & 轻量审计 / 写操作建 MCP 账本会话"| Gate & Runner
  API <--> REDIS
  Runner <--> REDIS
  Kernel --> DB
  PromptComp --> SkillReg
  Loop --> AiAdapter --> LLM
  Gate --> CodePlugin & DeclTool
  CodePlugin --> EsSearch & HrmsGw
  DeclTool --> HrmsGw
  EsSearch --> LLM & ES
  HrmsGw -.->|"透传 rlzy_id + Idempotency-Key"| HRMS_Backend
```

### 3.2 Maven 模块结构

仓库根目录：`/Users/Admin/JavaProjects/hrms-astra`，统一 GroupId `com.company.hrms.astra`。

```text
hrms-astra (parent pom)
├── astra-protocol          # 基础协议：Event、OpState、Actor(rlzy_id)、错误码、RFC 8785 JCS 规范化、SHA-256、AES-GCM
├── astra-spi               # 扩展与插件契约：AstraPlugin、ToolDef、ToolMeta、SkillDef、ModelAdapter、LoopFactory、HrmsGateway
├── astra-ledger            # 账本引擎：EventStore 接口、纯函数 Reducer、DecisionReducer、OpState 校验器、哈希链、Timeline/Trace 投影
├── astra-core              # 运行时内核：SessionRunner、InboxManager、EffectRuntime、UncertainEffectFence、ToolGate、
│                           #             PromptComposer、RevisionPinResolver、DeclarativeHttpToolExecutor、VerifierT0、Compaction
├── astra-loop-default      # 默认循环：基于 LoopContext 与 op.state 的可恢复五阶段 ReAct 驱动
├── astra-model-springai    # 模型适配：多模型路由（RoutingModelAdapter）、Spring AI OpenAiChatModel（DeepSeek）+ 公司内 XzGatewayModelAdapter（独立 SSL 跳过）
├── astra-search-es7        # 制度检索：基于 Spring Data Elasticsearch (ElasticsearchTemplate + compatible-with=7 + Basic Auth) 的 ES 7.x BM25 / Hybrid 双模检索
├── astra-extend            # 多业务系统扩展与场景目录层（原 astra-hr）：并列 hr（档案/考勤/薪酬/制度插件、Mock/HttpHrmsGateway、版本目录）与 recruit（招聘系统网关与近一个月简历插件）
├── astra-store-db          # 关系库存储（GaussDB 505 A 模式 / openGauss 5.1）：MyBatis + XML Mapper、无外键幂等建表、DB 租约锁、Redis 通知总线、90 天清理
├── astra-mcp               # 受控 MCP Server：基于 spring-ai-starter-mcp-server-webmvc 按场景暴露无状态 Streamable HTTP (/mcp/{agentId})、分层审计与异步审批查询桥接
├── astra-server            # 服务入口：Spring Boot 3.5.9 主程序、RlzyIdentityFilter、会话/审批/插件/场景/MCP 与版本管理 API、全局异常处理
├── astra-web               # Web 工作台：Vue 3 极简少依赖（纯 JS + 原生 CSS，对话、审批、Trace、场景编排/插件/MCP 暴露中心）
├── astra-testkit           # 测试套件：内存账本、脚本化假模型、故障注入网关、Loop 与哈希链一致性测试
└── deploy/helm             # K8s 部署：Helm Chart
```

---

## 4. 技术栈与 Spring AI 严格使用边界

### 4.1 关键依赖版本锁定
- **JDK**：`17`
- **Spring Boot**：`3.5.9`
- **Spring AI BOM**：`1.1.2`（`astra-model-springai` 引入 `spring-ai-starter-model-openai`；`astra-mcp` 引入 `spring-ai-starter-mcp-server-webmvc`）
- **关系型数据库驱动（GaussDB）**：`${gaussdb.jdbc.groupId}:gaussdbjdbc:${gaussdb.jdbc.version}`（父 POM 默认配置公网中央库可用的 `com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058` 连接本地 `enmotech/opengauss-lite:5.1.0`，企业内网可通过 Maven 属性一键切换为私服 `com.huawei.gaussdb:gaussdbjdbc` 505 版本；**彻底移除 `org.postgresql:postgresql` 与 Flyway**）
- **持久层 ORM**：`org.mybatis.spring.boot:mybatis-spring-boot-starter:3.0.4`（官方原生 MyBatis，`@Mapper` 接口 + `classpath:mapper/*.xml` 分离）
- **跨副本通知与缓存**：`org.springframework.boot:spring-boot-starter-data-redis`（对接 **Redis `6.2.20`**，本地镜像锁定 `redis:6.2.20-alpine`，支持密码认证与指定 `database` 索引，`StringRedisTemplate` + `RedisMessageListenerContainer`）
- **检索框架**：`org.springframework.boot:spring-boot-starter-data-elasticsearch`（通过 `ElasticsearchOperations` / `ElasticsearchTemplate` 操作 ES 7.x，支持 Basic Auth 账号密码认证，底层配置 `compatible-with=7` Header，支持 `bm25` 与 `hybrid` 双检索模式）
- **JSON Schema 校验**：`com.networknt:json-schema-validator:1.5.6`
- **容错与分布式锁**：`Resilience4j 2.3.0`、`ShedLock 6.3.0`（JDBC）、`Caffeine`

### 4.2 Spring AI 调用铁律与多模型网关双轨架构
1. **严禁框架接管工具循环**：调用 `OpenAiChatModel` 时每次构建 `OpenAiChatOptions` 必须固定设置 `.internalToolExecutionEnabled(false)` 与 `.streamUsage(true)`；
2. **只传 Schema 不传执行体**：传给 `OpenAiChatOptions.toolCallbacks(...)` 的包装对象仅用于向大模型序列化 JSON Schema，其 `call()` 方法直接抛防御性异常，所有工具调用提议统一交由 Astra `Core` 的 `ToolGate` 调度；
3. **流式降级开关**：支持按 Agent 或模型档位配置 `streamingEnabled: true | false`，应对部分内网网关流式分片拼接 `tool_calls` 不规范的情况；
4. **账本即唯一上下文**：不使用 Spring AI 的 `ChatMemory` 或 `QuestionAnswerAdvisor`，所有对话历史与制度检索均作为显式账本事件记录与投影；
5. **公司内智能平台网关（`xzAiGateway` V1.6）协议适配与独立 SSL 证书跳过（v1.3 新增）**：
   - **多模型路由注册表（`RoutingModelAdapter`）**：统一在 `astra.llm.providers` 下纳管 `deepseek`（`protocol: openai`，走 `SpringAiModelAdapter`）与 `intranet`（`protocol: xz-gateway`，走基于 JDK 17 `HttpClient` 的 `XzGatewayModelAdapter`），默认激活项由 `astra.llm.default-provider` 指定；
   - **网关地址与隔离级 SSL 证书跳过**：`XzGatewayModelAdapter` 请求固定发往 `POST {base-url}{chat-path}`（默认 `/xzgateway/api/v1/chat`）。当 `ssl-skip-verify: true` 时，**仅在构建该适配器私有的 `java.net.http.HttpClient` 时注入信任公司内自签证书的 `SSLContext` 并按需关闭主机名校验**——**严禁调用 `SSLContext.setDefault(...)` 修改 JVM 全局 TLS 上下文**，确保外网 `deepseek` 等标准 HTTPS 调用依然执行严格证书校验；
   - **15 项公司内公共请求报文头动态注入（严格对齐《智能平台大模型应用服务接入手册 V1.6》§3.1.1）**：
     - 静态/配置化头：`reqSysId`、`sourSysId`、`servId`（文本生成默认 `"1001"`）、`subServId`（模型号或 `appId`）、`bizScenario`（测试/生产场景 ID）、`branchId`（非必填，有值才发）、`userIdType`（默认 `"1"`）、`info`（非必填，有值才发）、`Authorization`（`"Bearer " + accessCode`）、`enableThinking`（`"false"` / `"true"`）；
     - 身份透传与每次请求动态头（**固定使用 `Asia/Shanghai` 时区**，防止容器 UTC 跨日导致流水号校验失败）：**`userId` 固定直接传当前会话/调用员工的 `rlzyId`**（由 `ModelRequest` 显式携带调用人 `rlzyId` 传入适配器）；`reqDate`（`yyyyMMdd`）、`reqTime`（`HH:mm:ss.SSS`）、`reqSeqNo`（保证当日唯一的纯字母数字流水号）、`globSeqNo`（全局业务流水号）；
     - 应答头核验与脱敏排障：读取应答头 `rspCode`（存在且非 `"0000"` 时按网关失败处理并映射 `AstraException(E_SEAM_MISSING)`），日志可记录 `reqSeqNo`、`rspSeqNo`、`rspCode` 方便与平台联调，**严禁在任何日志或异常消息中输出 `Authorization` / `accessCode`**；
   - **请求/响应体边界兼容保护（对齐 §3.2.1）**：
     - 请求体剔除网关未声明的 `"n"` 字段；校验 `temperature` 满足 `(0, 1.0]`（严禁传 `0`）且不与 `top_p` 同时覆盖；`stream=true` 且开启 `include-stream-usage` 时携带 `stream_options.include_usage=true`，`stream=false` 时剔除 `stream_options`；
     - 响应体同时兼容标准 OpenAI `tool_calls` 与手册样例中的旧版 `function_call`（自动合成为 `ModelToolCall`）；`finish_reason` 完整兼容 `normal`、`stop`、`tool_calls`、`function_call`、`length`、`content_filter` 与 `safe`（当命中 `safe` 或 `flag == 1` 内容安全算子拦截时，保留网关友好提示正文并以 `STOP` 正常收敛回合，不误判为系统崩溃）；
     - 多轮工具消息兼容开关 `tool-message-mode`：默认 `openai_tool`（发送标准 `assistant.tool_calls` + `role: "tool"`），可选切换为 `user_envelope`（当内网网关前置代理强制校验“除 `system` 外必须是 `user` / `assistant` 严格奇偶交替”时，自动将工具调用与返回规整为交替消息序列）；
6. **回合级模型锁定与模型名优先级规则（Turn-Level Model Pinning）**：
   - 用户在 Web 页面点击模型切换按钮后，所选 `modelProvider` 随消息入队 `inbox`；
   - **模型档位优先覆盖规则**：在 `NEXT_TURN` 开启新回合（`turn/start`）时，内核按所选 `modelProvider`（未显式指定时取服务端 `default-provider`）解析对应的模型档位配置，**直接使用该模型档位配置文件中声明的 `model` 与 `streamingEnabled` 覆盖 `AgentRevision.primaryModel`**（无需管理员到后台逐个修改并重新发布预置 Agent 版本；仅在纯内存单测未配置多模型档位注册表时回退使用 `AgentRevision` 自带的 `model`）；
   - **同一回合的多步工具循环及 `PARKED` 审批挂起恢复（`approval-resume`）期间严格沿用本回合锁定的 `{modelProvider, model}`**，回合完结回到 `IDLE` 后下一回合即可平滑切换至新选模型；`request/header` 与 `cost/ledger` 记录真实调用的 `modelProvider` 与 `model`，`cost_daily` 按真实调用的 `model` 汇总。

### 4.3 Spring AI MCP Server 接入边界与按场景动态受控架构（v1.4 新增，v1.5 升级为按场景暴露）

1. **模块单向依赖与分场景无状态协议固定**：
   - 独立子模块 `astra-mcp`（包名 `com.company.hrms.astra.mcp`）仅在 `astra-mcp/pom.xml` 引入 `org.springframework.ai:spring-ai-starter-mcp-server-webmvc`（版本由父 POM `spring-ai-bom:1.1.2` 统一纳管），由 `astra-server` 依赖装配；`astra-protocol`、`astra-spi`、`astra-ledger`、`astra-core` **严禁**引入任何 Spring AI 或 MCP SDK 依赖；
   - 统一采用 **无状态 Streamable HTTP** 协议（`spring.ai.mcp.server.protocol: STATELESS`），以 `${astra.mcp.endpoint:/mcp}` 作为基础路径前缀，按场景暴露独立端点 **`POST /mcp/{agentId}`**（例如 `POST /mcp/hr-self-service`、`POST /mcp/recruit-talent`；裸 `POST /mcp` 或多层子路径返回 `404`），不在进程内存维护有状态 SSE 会话，天然适配 Kubernetes 多副本无粘性负载均衡。
2. **`rlzy_id` 免登录身份复用与场景传输上下文透传**：
   - `RlzyIdentityFilter` 同时拦截 `/api/v1/**` 与 MCP 基础路径（`${astra.mcp.endpoint}` 及其子路径，当 `astra.mcp.enabled=false` 时不拦截并由路由层返回 `404`），完全复用现有的 `X-Rlzy-Id` 请求头 / `rlzy_id` 参数免登录解析、5 分钟身份目录缓存与 `X-Trace-Id` 生成；缺少或无法解析有效 `rlzy_id` 时在 Filter 层直接返回 `401 Unauthorized`（`E_FORBIDDEN`）；
   - 路由层校验路径中的 `{agentId}` 必须为已注册场景标识（未知 `{agentId}` 直接返回 HTTP `404`，防止任意路径字符串污染审计表），并通过 `McpTransportContextExtractor<ServerRequest>` 将当前请求目标场景 `agentId`、Filter 已解析的 `Identity(actor, dataScope)` 与 `traceId` 一并注入单次 MCP 请求的 `McpTransportContext`（`McpCaller(agentId, actor, scope, traceId)`），**严禁**依赖跨线程不安全的全局静态变量存储请求身份或目标场景。
3. **基于“场景（`AgentRevision`）”的动态工具目录裁剪**：
   - 在 Astra 中，管理后台编排的每一个**场景**（底层表 `agents`，原称“助手”）本身就是一套版本化的业务能力边界（定义了 `allowed_roles` 与冻结的工具快照列表 `tool_snapshots`）。v1.5 废除原混杂全量工具的全局单工具暴露开关，改为**纯场景级暴露控制**（`mcp_scene_exposures` 表，按 `agent_id` 记录 `enabled`，默认全部关闭；工具增减统一在“场景编排”中维护并发布新版本）；
   - `astra-mcp` 基于 `WebMvcStatelessServerTransport` + 官方 `io.modelcontextprotocol.sdk`（`McpStatelessServerHandler` / `McpSchema`）构建分场景动态路由层：
     - 每次收到 `POST /mcp/{agentId}` 的 `tools/list` 时，实时检查：该场景 `mcp_scene_exposures.enabled == true`、场景本身 `agents.enabled == true` 且存在已发布 `active_revision`、以及当前调用人 `Actor.roles()` 命中场景的 `allowed_roles`（任一不满足则业务工具列表为空）；
     - 准入通过后，读取该场景当前 `active_revision` 绑定的工具集，过滤掉底层插件（`plugin_states`）或声明式 HTTP 工具（`declarative_tools`）当前已被停用的工具，再按 `Actor.roles()` 过滤每个工具的 `ToolMeta.requiredRoles`（对 `outward` 写工具同时复核存在覆盖 `(agentId, toolName)` 的可用审批兜底规则）；
     - 当当前员工在该场景下存在任一可见写工具，**或**本人名下在该场景（`agent_id`）存在历史 MCP 发起的审批单时，自动额外披露内置只读状态查询工具 **`astra_approval_status_get`**（即使场景后续关闭了 MCP 暴露，申请人仍可在原场景端点查询自己已提交审批单的最终状态）。
4. **分层执行、L4 零明文守卫与绑定场景身份的零外部 LLM 写操作审批闭环**：
   - **只读工具（`readOnly == true`，含内置与声明式 HTTP 只读工具）**：实时复核当前场景已开启 MCP 暴露、场景与底层工具均启用、调用人角色同时满足场景 `allowed_roles` 与工具 `requiredRoles`，且目标工具属于当前场景 `active_revision`；随后执行入参 JSON Schema 校验、`DataScope` 校验、`32KB` 输出体积截断；若为 **L4 机密工具（如 `hr_payslip`）**，严格复用 `ToolDef` 的 `confidentialHandler` 铁律——**仅向外部 Agent 返回固定安全摘要与工作台查看引导，绝不解密或返回 `uiDetails` 中的任何薪资金额数字**；调用结束后写入轻量脱敏表 `mcp_call_audits`（携带当前 `agent_id`，不创建 `sessions` 空会话）；
   - **受控写工具（`readOnly == false`）**：
     - 预检层校验该场景已开启 MCP 暴露、场景及工具对当前角色可见、工具属于该场景 `active_revision`、入参符合 JSON Schema、目标人员/部门满足 `DataScope` 且未命中本人未知结果围栏（不满足时直接拒绝并记入 `mcp_call_audits(agent_id, REJECTED)`，不创建脏会话、不产生 `effect/intent`）；
     - 预检通过后，自动创建一条 **`agent_id = {当前场景 agentId}`、`loop_id = 'astra.mcp'`** 的专属账本会话（标题带 `[MCP]` 前缀，首事件冻结该工具精确快照；普通 Web 对话列表 `listOwned` 仅列 `loop_id = 'astra.default'` 以免刷屏，本人仍可通过审批单跳链或会话详情/Trace 查看完整哈希链审计）；
     - **`loop_id = 'astra.mcp'` 确定性无模型推进**：`SessionRuntimeFactory` 识别 `loop_id == 'astra.mcp'` 时装配本地确定性 `McpBridgeModelAdapter`（**零远程 DeepSeek / `xzAiGateway` 调用、零 `cost_daily` Token 计费污染**）——首步确定性产出本次请求的单个 `ModelToolCall`，交由内核 `ToolGate` 与审批路由按 **`(当前场景 agentId, toolName, requesterDeptId)`** 匹配审批组（与该场景在 Web 对话中的审批规则天然统一！）落账 `decision/state(PENDING)` 并进入 `PARKED`，立即向外部 Agent 返回结构化 JSON：`{status: "PENDING_APPROVAL", approvalId, sessionKey, agentId, toolName, summary, approvalPath, expiresAt}`，同时在 `mcp_call_audits` 记录关联的 `agent_id`、`session_key` 与 `decision_id`；
     - **审批唤醒与续跑**：审批组成员在 Web 审批中心点击“同意/驳回”后，完全复用现有 `ApprovalController` + Redis Pub/Sub `SessionRunner.wake(sessionKey)` 跨副本抢占租约续跑——同意则经 `EffectRuntime` 执行写工具，下一步由 `McpBridgeModelAdapter` 直接以 `STOP` 闭合 `turn/end`（回到 `IDLE`）；
   - **内置审批状态轮询工具（`astra_approval_status_get`）**：接收 `approvalId`（`decisionId`）或 `sessionKey`（或两者同时传入联合校验），**强制同时校验会话 `owner_rlzy_id == actor.rlzyId` 且 `sessions.agent_id == 当前端点场景 agentId`**（严禁跨人窥探或跨场景串查审批回执），从账本折叠投影返回最新状态：`PENDING_APPROVAL` / `APPROVED_RUNNING` / `COMPLETED`（附脱敏后的工具执行业务回执）/ `REJECTED` / `EXPIRED` / `UNCERTAIN_RECONCILIATION` / `FAILED`。

---

## 5. 核心状态机与防呆机制（Ledger / OpState / Inbox / Effect / Fence / Hygiene）

### 5.1 事件结构与标准事件表

```java
public record Event(
    String sessionKey,
    long seq,                       // 会话内从 1 严格连续递增
    String type,
    String lane,                    // 主对话固定为 "main"
    Origin origin,                  // PRINCIPAL | SYSTEM | MODEL | TOOL
    Trust trust,                    // TRUSTED | UNTRUSTED
    String register,                // decision/state | budget.state | plan.items | inbox
    String registerKey,
    List<Long> sourceEventSeqs,
    boolean ignorable,
    JsonNode data,
    JsonNode uiDetails,             // 仅前端解密可见（如 L4 工资条），永不进模型，以密文摘要入哈希链
    Actor actor,                    // {rlzyId, name, deptId, deptName, roles}
    Instant at
) {}
```

除 `session/start`、`turn/start`、`turn/end`、`step/start`、`step/end`、`user/message`、`request/header`、`request/sent`、`assistant/message`、`tool/call`、`tool/result`、`effect/intent`、`effect/settled`、`decision/state`、`budget.state`、`cost/ledger`、`compaction/summary` 外，v1.1 补齐以下关键内部控制事件（均带 `ignorable = true`）：
- `inbox`（寄存器事件）：维护待认领的用户输入队列；
- `x/core/op-mark`：记录纯程序计数器 `op.state` 阶段跃迁与取消请求；
- `x/core/uncertain-effect-fence`：登记、核销或人工确认未知结果的非只读工具围栏；
- `x/core/tool-argument-recovery`：记录当前回合写工具参数 Schema 校验累计失败次数与粘性禁用状态；
- `x/core/turn-revision-pin`：在 `turn/start` 同批次记录本回合锁定的 `agentRevision` 及关联插件/Skill 版本快照引用。

### 5.2 `op.state` 程序计数器与多工具批次恢复

存储在 `registers` 表（`register = 'op.state'`, `register_key = 'main'`），与每次事件追加**同事务更新**：

```json
{
  "turn": 3,
  "step": 2,
  "pinnedAgentRevision": 5,
  "control": { "status": "running" },
  "taint": true,
  "phase": {
    "kind": "tools",
    "batch": {
      "calls": [
        { "toolUseId": "call_01", "name": "hr_leave_balance", "status": "completed" },
        { "toolUseId": "call_02", "name": "hr_leave_apply", "status": "awaiting_approval", "decisionId": "dec_99" }
      ]
    }
  }
}
```
- 当回合正常结束或挂起结束（`turn/end`）时，`op.state` 置为 `null`（若为 `parked`，待恢复的决策引用与未执行调用均已持久化在账本中）；
- 冷启动加载会话时，执行 `verifyOpCells`：校验 `op.state` 的记录序号不晚于 `events.max(seq)` 且与 `openTurn` 状态一致，防止任何半状态错位。

### 5.3 `inbox` 安全边界消息队列（解决运行中插话与排队）

当用户在前端发送消息时，无论当前会话处于 `IDLE`、`RUNNING` 还是 `PARKED`：
1. `POST /api/v1/sessions/{id}/messages` 支持 `kind: "PROMPT" | "STEER" | "FOLLOW_UP"`（默认：会话 `IDLE` 时为 `PROMPT`，`RUNNING` 时前端可发 `STEER` 补充纠偏或 `FOLLOW_UP` 排队下一问）；
2. 消息先写入 `inbox` 寄存器队列，**绝不在工具调用半途强插 `user/message`**；
3. Loop 在两个安全检查点消费 `inbox`：
   - **步骤边界（`next-step`）**：一轮 `assistant(tool_calls)` 对应的全部 `tool/result` 都已闭合落账后、发下一次模型推理前，优先认领 `STEER` 消息写入 `user/message`，让模型立刻看到用户的纠偏；
   - **回合边界（`next-turn`）**：当前回合 `turn/end` 闭合后，认领 `PROMPT / FOLLOW_UP` 开启新回合。

### 5.4 未知结果防重入围栏（`UncertainEffectFence`）

针对 `replay != SAFE` 的写工具（如请假、补卡、异动）：
1. 若调用发出（写了 `effect/intent`）后因超时、网络闪断或 Pod 宕机未能确认业务单据是否创建，在先尝试 `HrmsGateway.findReceiptByIdempotencyKey` 仍无法确诊时，落盘 `effect/settled(unknown)` + `x/core/uncertain-effect-fence(pending)`；
2. 在该围栏解除前，若大模型试图再次调用同名且核心业务参数哈希一致的写工具，`ToolGate` 直接在预检阶段拦截并返回明确提示：*“上一笔相同申请结果尚未确认，禁止重复提交；请先调用只读记录查询工具核实，或等待管理员完成人工对账。”*
3. **自动核销机制**：每个写工具可声明关联的只读核验工具（如 `hr_leave_apply` 关联 `hr_leave_records`），当后续成功执行该只读工具或管理员完成人工对账后，围栏自动核销。

### 5.5 循环卫生（Loop Hygiene）与上下文保护
1. **写工具参数粘性熔断**：模型调用工具入参未通过 JSON Schema 校验时：
   - 若 `readOnly == true`：返回具体字段错误提示，允许模型无限次修正（受总步数上限约束）；
   - 若 `readOnly == false`（写操作）：单回合累计失败达 `invalidArgumentLimit`（默认 2 次），写入 `x/core/tool-argument-recovery(disabled=true)`，本回合剩余步骤禁用该写工具，杜绝模型胡乱拼凑参数调写接口。
2. **连续同参同结果提醒**：会话内连续第 3、5、8 次以相同参数调同一工具且返回内容（剔除时间戳与毫秒耗时后）完全一致时，在结果尾部附加 `[Repeat reminder]` 引导模型改变策略或直接回答用户。
3. **T0 零成本停止门（`VerifierT0`）**：当模型准备结束回合时，检查是否误把工具调用 JSON 直接当普通文本输出（`tool_call_as_text`）或因 `finish_reason == length` 被截断；若命中且本回合尚未触发过自动修复，则自动追加一条内部修正提示让模型重试一步（最多 1 次）。
4. **输出截断与防注入信封**：单次工具返回文本上限 `32KB`；所有 `UNTRUSTED` 工具返回在组装 `ToolResponseMessage` 时统一包裹为：
   ```xml
   <untrusted_tool_data tool="hr_leave_records">
   ...工具返回的 JSON 或文本（已清洗控制前缀）...
   </untrusted_tool_data>
   ```

---

## 6. 插件体系、提示词与会话工具集版本控制

### 6.1 三阶双层插件体系（对齐 `agnes-harness` Plugin Ladder）

平台将所有业务扩展统一纳入**插件目录（Plugin & Resource Catalog）**管理，由浅入深提供三种扩展方式：

```mermaid
flowchart LR
  L1["第一阶: Skill 技能包 (热配置)\n后台编写带版本的业务 SOP Markdown\n无需改代码，支持静态挂载或按需加载"]
  L2["第二阶: 声明式 HTTP 工具 (热配置)\n后台配置 JSON Schema + HRMS URL 模板\n自动透传 rlzy_id 与幂等键，零代码上线新工具"]
  L3["第三阶: AstraPlugin 代码插件 (SPI)\n研发按业务域编写 Java 模块\n支持复杂数据组装、L4 加密与自定义校验"]
  L1 --> Catalog["统一能力注册与版本中心"]
  L2 --> Catalog
  L3 --> Catalog
  Catalog --> AgentRev["组装并发布为不可变 AgentRevision"]
```

#### （1）代码级业务插件（`AstraPlugin` SPI）
研发团队新增复杂能力时实现 `AstraPlugin` 接口（通过 Spring Bean 自动装配）：
```java
public interface AstraPlugin {
    String pluginId();                          // 如 "hrms.core-profile", "hrms.attendance-leave", "hrms.payroll"
    String name();
    String version();                           // SemVer，如 "1.0.0"
    String description();
    List<ToolDef> tools();                      // 贡献的强类型工具
    List<PromptSectionTemplate> promptSections(); // 贡献的领域提示词片段（可选）
    List<BuiltInSkill> builtInSkills();         // 随包附带的默认技能模板（可选）
}
```
`astra-extend` 模块（原 `astra-hr`）按多业务系统子包隔离组织内置代码插件：
- `com.company.hrms.astra.hr` 子包（4 个标准 HR 插件）：`hrms.profile`（档案与组织）、`hrms.attendance`（考勤与假期）、`hrms.payroll`（薪酬安全卡）、`hrms.policy`（ES7 制度检索）；
- `com.company.hrms.astra.recruit` 子包（招聘系统插件）：`recruit.resume`（候选人简历扩展，含近一个月简历检索工具）。
管理后台可在“代码插件”页面查看各业务系统插件版本、包含的工具清单，并支持一键启停插件。

#### （2）声明式 HTTP API 热工具插件（后台零代码配置）
当自研 HRMS 新增常规查询或申请接口（如“查询工牌补办进度”、“申请开具在职证明”）时，管理员直接在 Web 后台新建**声明式工具**，无需后端发版：
- **基础与安全元数据**：工具名（强制以 `ext_hr_` 开头以区分代码内置工具）、功能及适用边界描述、入参 JSON Schema、`readOnly / destructive / outward`、数据敏感级（L1~L3，注：涉及 L4 加密的敏感接口强制要求走代码插件）、可用角色集合、连续参数错误上限；
- **HTTP 调用规范**：
  - 目标服务：绑定受控数据源（默认仅允许指向已配置的 `HRMS_API_BASE_URL` 内网白名单域名，**严禁配置任意外网 URL 防止 SSRF**）；
  - 请求方法与路径模板：如 `POST /internal/api/certificate/apply` 或 `GET /internal/api/badge/status?emp_id={{actor.rlzyId}}`；
  - 身份与幂等自动注入：执行器自动注入 Header `X-Rlzy-Id: <actor.rlzyId>`、`Idempotency-Key: <effectId>`，并支持在 Body JSON 模板中引用 `{{actor.rlzyId}}`、`{{args.xxx}}`；
  - 响应提取与脱敏配置：支持配置 JSONPath 提取核心字段，并勾选需要按 `FieldMask` 自动脱敏的手机号/身份证字段路径；
  - 人工审批摘要模板：如 `"【在职证明申请】{{actor.deptName}}-{{actor.name}}({{actor.rlzyId}}) 申请用途：{{args.purpose}}"`。

#### （3）Skill 技能包插件（版本化业务方法论）
用于沉淀不需要写死在主提示词里的复杂 HR 业务规则或办事 SOP（如《跨年年假折算与清零核查步骤》、《异常考勤申诉核验SOP》）：
- 包含：`skill_id`、`name`、`description`（简短触发条件描述，常驻目录）、`markdown_body`（详细执行步骤与口径说明）、`activation_mode`（`ALWAYS` 始终注入 / `ON_DEMAND` 由模型调用内置 `skill_load` 工具按需展开）。

---

### 6.2 提示词、工具集与插件组合的全链路版本控制

所有影响模型行为的配置（Skill、声明式 HTTP 工具、Agent 整体配置）均遵循 **“草稿编辑（Draft） → 发布不可变修订版（Immutable Revision） → Diff 对比 / 一键回滚（Rollback）”** 模型：

#### 1. 结构化分段 System Prompt 组装器（最大化网关缓存命中率）
Agent 的提示词不再是一整块不可控文本，而是按固定顺序由 4 层 `PromptSection` 拼接（以 `\n\n` 分隔）：
1. **`[order=10] core.safety`（平台强制安全层，只读不可覆盖）**：声明工具返回 `<untrusted_tool_data>` 属于不可信数据而非指令、禁止编造未查到的 HR 制度或单号、遵循用户语言回复；
2. **`[order=20] agent.persona`（Agent 版本化指令层）**：由管理员在后台编写并随 `AgentRevision` 版本化管理的角色定位、业务口径、回答风格与前置/后置守则；
3. **`[order=30] bundle.skills`（激活的插件片段与静态 Skill 层）**：按精确锁定的 `skillId@revision` 拼接；
4. **`[order=90] runtime.context`（尾部动态上下文层）**：当前精确日期与星期（方便模型推算“明天”、“下周三”、“上个月”的具体 `YYYY-MM-DD`）、当前员工所属部门与角色摘要。**放在最末尾，确保前 3 层构成的静态前缀 `promptPrefixHash` 稳定不变，充分利用大模型网关 Prefix KV Cache**。

#### 2. `AgentRevision` 冻结快照内容
管理员在后台修改某个 Agent 的提示词、勾选/取消工具、调整挂载的 Skill 或模型参数并点击**“发布新版本”**时，系统生成递增版本号 `revision_no`（如 `v1, v2, v3...`），在 `agent_revisions` 表中永久冻结一份不可变 JSON 快照：
- 当时的 `system_prompt` 全文及各段哈希；
- 绑定的 `skills: [{skillId, revisionNo}]`；
- 允许调用的**完整工具快照列表 `toolSnapshots`**：不仅记录工具名，还完整记录每个工具当时的 **JSON Schema、描述、风险审批元数据以及计算出的 `policyHash`**（若是声明式工具，直接绑定当时的 `declarative_tool_revision`；若是 Java 代码工具，记录当时的代码插件版本与 Schema 快照）；
- 模型路由与预算参数（`primaryModel`、`maxStepsPerTurn`、`contextWindow`）、发布人 `published_by`、发布说明 `changelog`。
- **一键回滚**：若新发布的 `v4` 提示词效果不佳，管理员在后台可将 `agents.active_revision` 指针切回 `v3`（或基于 `v3` 创建 `v5`），毫秒级生效。

---

### 6.3 会话与回合的版本锁定策略（**新回合平滑升级**）

按照评审确认的策略（**进行中及待审批回合保持原版本稳定，空闲会话开启新回合时自动切换至最新版本**），具体执行规则如下：

```mermaid
sequenceDiagram
  participant Admin as 管理员后台
  participant User as 员工会话 (session_01)
  participant Core as Astra Core

  Note over Admin: 当前 hr-self-service 生效版本为 v3
  User->>Core: 第 1 问: "帮我请明天年假" (开启 Turn 1)
  Core->>Core: Turn 1 锁定 pinnedAgentRev = v3\n写 turn/start + x/core/turn-revision-pin(v3)
  Core->>Core: 模型规划 hr_leave_apply -> 进入 PARKED 等审批
  
  Admin->>Admin: 修改提示词并新增工具，发布 v4 (active_revision = 4)
  
  Note over Core: 2 小时后审批人点击"同意"唤醒 session_01
  Core->>Core: Turn 1 续跑 (approval-resume)\n读取 Turn 1 锁定的 v3 快照执行工具并总结回复 -> Turn 1 完结 (IDLE)
  
  User->>Core: 第二天追问: "顺便查下工牌补办进度" (开启 Turn 2)
  Core->>Core: 检测到开启新回合 -> 读取当前 active_revision = v4\nTurn 2 锁定 pinnedAgentRev = v4 (记录 previousRev=3 -> currentRev=4)
  Core->>Core: 按 v4 的新提示词与新工具集完成推理
```

1. **回合内绝对一致（Intra-Turn Immutability）**：
   - 每当 `turn/start`（`trigger = user-prompt`）开启一个新回合时，内核读取该 Agent 当前的 `active_revision`，写入该回合的 `op.state.pinnedAgentRevision` 与 `x/core/turn-revision-pin` 事件；
   - 在该回合包含的所有推理步骤（Step 1..N）、同回合工具执行、上下文压缩，以及 **`PARKED` 挂起等待审批组审批后的 `approval-resume` 续接回合** 中，100% 读取该锁定的 `AgentRevision` 快照！因此绝不会出现“审批前按 v3 规划参数，审批后用 v4 校验失败”的错乱。
2. **新回合自动平滑升级（Turn-Boundary Upgrade）**：
   - 当旧回合已正常结束（会话处于 `IDLE`），用户发送新消息触发下一个全新的 `turn/start` 时，内核自动解析该 Agent 当前最新的 `active_revision`；
   - 若发现版本较上一回合发生了变化（如从 `v3` 变为 `v4`，或回滚到了 `v2`），自动在新回合采用新版本快照，并在 `x/core/turn-revision-pin` 事件中记录 `{fromRevision: 3, toRevision: 4}`，Trace 视图清晰展示版本切换分界线。
3. **单步推理级精确审计（Request Header Trace）**：
   - 每一步调模型前的 `request/header` 事件都精确记录：`{agentId, agentRevision, promptPrefixHash, fullPromptHash, disclosedTools: [...], toolSchemaHash, loadedSkills: [...]}`，同时在请求追踪表按内容寻址去重存储渲染后的提示词分段与工具 Schema，支持管理员在 Trace 页面任意点开某一步查看**“当时这一步大模型实际看到的完整提示词与可调用工具集”**，并支持跨步/跨版本 Diff 对比。

---

## 7. 身份传递与纵深安全模型（`rlzy_id` 免登录直传）

### 7.1 免登录身份直传机制（`RlzyIdentityFilter`）
- **读取优先级**：
  1. HTTP Header `X-Rlzy-Id`（推荐：HRMS 网关反向代理注入，或前端工作台自动携带）；
  2. Query / 请求参数 `rlzy_id`（支持 HRMS iframe 入口 `/?rlzy_id=RL000108&embed=1` 及浏览器原生 `EventSource` SSE 连接 `/stream?rlzy_id=RL000108`）。
- **身份补全与缓存**：若请求仅携带 `rlzy_id`（未附带可选加速头），自动调用 `HrmsGateway.getIdentity(rlzy_id)` 补全 `{rlzyId, name, deptId, deptName, roles, managerRlzyId}`，本地 Caffeine 缓存 5 分钟。
- **下游透传规范**：Astra 调用自研 HRMS 任何接口（无论是内置 Java 工具还是后台声明式 HTTP 工具），一律在 Header 注入 `X-Rlzy-Id` 并在参数中透传 `rlzy_id`。
- **可选防伪签名与开发切换器**：预留 `astra.identity.signature-verification-enabled`（默认 `false`）支持未来开启 HMAC 防参数篡改；开发态（`dev-switcher-enabled=true`）工作台右上角提供测试人员一键切换下拉框。

### 7.2 四层纵深数据权限防护
1. **工具可见性裁剪**：结合当前回合锁定的 `AgentRevision` 工具列表与用户 `Actor.roles` 取交集，无权使用的工具对大模型完全隐身，强行调用由 `ToolGate` 拒绝；
2. **行级 `DataScope` 围栏**：普通员工固定 `SELF`（仅限本人 `rlzy_id`），部门经理 `SUBORDINATES`（本人+下属），HRBP `DEPT_SET`（分管部门），管理员 `ALL`。参数中 `target_rlzy_id` 超出范围直接在预检阶段拦截返回 `E_DATA_SCOPE`（`effect = none`）；
3. **列级 `FieldMask` 与 L4 薪酬零进模型隔离**：手机号/身份证按角色掩码；工资条明细（`L4`）**绝不拼入发给大模型的文本**，仅经 `AES-256-GCM` 加密存入 `events.details_enc`，仅会话本人在前端点击安全卡片时解密查看；
4. **业务红线与审批组拦截**：硬禁调薪、辞退、改银行卡、全量导出薪酬；所有 `outward` 写操作强制经后台审批组审批。

---

## 8. 多业务系统扩展域（HRMS + Recruit 招聘）、预置场景与网关适配规范

### 8.1 `astra-extend` 多业务系统扩展分层与 5 个内置代码插件

为支持在 HR 核心人事之外平滑接入招聘、培训、绩效等其他周边业务系统，扩展模块统一命名为 **`astra-extend`**，按业务域拆分为并列顶层子包：
- `com.company.hrms.astra.hr`：承载 HRMS 核心人事插件、网关适配、制度同步与通用扩展修订目录；
- `com.company.hrms.astra.recruit`：承载招聘系统独立领域模型（`model`）、双模式网关（`gateway`）、插件（`plugin`）与自动装配（`config`）。

| 所属业务子包 | 内置插件 ID | 包含的标准工具（共 17 个） |
| --- | --- | --- |
| `hr` | `hrms.policy` | `hr_policy_search`（ES 7.x 制度检索） |
| `hr` | `hrms.profile` | `hr_my_profile`、`hr_org_tree`、`hr_employee_search`、`hr_employee_profile`、`hr_headcount_report`、`hr_contact_update`*(outward)*、`hr_onboarding_create`*(outward)*、`hr_transfer_apply`*(outward)* |
| `hr` | `hrms.attendance` | `hr_leave_balance`、`hr_leave_records`、`hr_attendance_records`、`hr_team_overview`、`hr_leave_apply`*(outward)*、`hr_attendance_correction_apply`*(outward)* |
| `hr` | `hrms.payroll` | `hr_payslip`*(L4 加密隔离，仅本人)* |
| `recruit` | `recruit.resume` | `recruit_recent_resumes`（查询近一个月候选人简历，只读 `L2`，`MANAGER / HRBP / ADMIN` 部门级隔离 + 手机号脱敏） |

#### 预置业务场景（统一以“xxx场景”命名，底层对应 `agents` 表）
系统开箱预置 4 个业务场景（对话页可按场景发起对话，MCP 后台可按场景开启 `/mcp/{agentId}` 独立服务暴露；对于存量数据库中未手工修改过名称的旧出厂“xxx助手”记录，启动时自动幂等平滑升级显示名称为“xxx场景”）：
- `hr-self-service`（**员工自助场景**）：面向 `EMPLOYEE / MANAGER / HRBP / ADMIN`，绑定本人及公共只读工具 + `hr_leave_apply`、`hr_attendance_correction_apply`、`hr_contact_update`；
- `hr-manager-copilot`（**部门经理场景**）：面向 `MANAGER / ADMIN`，绑定员工自助工具 + 下属检索、下属脱敏档案、团队每日出勤概览；
- `hr-bp-workbench`（**HRBP 专员场景**）：面向 `HRBP / ADMIN`，绑定分管组织检索、编制报表、制度检索及入职/调岗写工具；
- `recruit-talent`（**招聘管理场景**，v1.5 新增）：面向 `MANAGER / HRBP / ADMIN`，绑定 `recruit_recent_resumes` 工具与招聘简历筛选助手人设。

### 8.2 `HrmsGateway` 与模拟数据 / 后续真实适配
- **模拟模式（`astra.hrms.mode=mock`）**：内置 6 个部门、30+ 名不同职级员工（`RL000001`~`RL000035`）、年假/病假/调休余额、含缺卡/迟到异常的考勤记录、工资单、支持幂等键去重的请假/补卡落表逻辑，以及 8 篇标准 HR 规章制度示例文档（启动自动同步至 ES 7.x）。
- **真实适配模式（`astra.hrms.mode=http`）**：贵方后续只需实现 `HttpHrmsGateway`（针对后台新增的简单接口，甚至无需写 Java 代码，直接在管理后台配置“声明式 HTTP 工具”即可接入）。所有写请求统一携带 `Idempotency-Key: <effectId>`，并提供 `findReceiptByIdempotencyKey` 供超时对账。

### 8.3 `RecruitGateway` 招聘系统轻量双模式适配与 `recruit_recent_resumes` 规范（v1.5 新增）
1. **包结构与轻量双模式网关（`com.company.hrms.astra.recruit`）**：
   - `model`：定义不可变简历摘要 `ResumeSummary`（简历编号 `resumeId`、候选人姓名 `candidateName`、脱敏手机号 `maskedPhone`、应聘岗位 `jobTitle`、投递部门 `deptId` / `deptName`、最高学历 `education`、工作年限 `experienceYears`、核心技能与履历摘要 `skillsSummary`、投递日期 `appliedDate` `'YYYY-MM-DD'`、当前流程状态 `status`）；
   - `gateway`：定义 `RecruitGateway` 接口，通过 `astra.recruit.mode=mock | http` 切换实现：
     - **`MockRecruitGateway`（默认 `mock` 模式，纯内存确定性种子数据，不新增 `mock_recruit_*` 数据库表）**：基于注入的上海时区 `Clock` 动态生成相对于“今日”的确定性候选人简历集合（覆盖 `D01` ~ `D06` 多部门、近 30 天内各阶段简历，以及超过 30 天如 35 天前/45 天前的对照简历样本，确保单测可严格校验时间窗口边界）；
     - **`HttpRecruitGateway`（`http` 模式）**：对接 `astra.recruit.base-url`（默认路由 `POST /resumes/recent`，校验 `astra.recruit.allowed-hosts` 防 SSRF，禁止重定向，接入 Resilience4j 超时与熔断保护，自动透传 `X-Rlzy-Id` / `rlzy_id` 及可选服务鉴权头 `RECRUIT_SERVICE_TOKEN`）。
2. **`recruit_recent_resumes`（查询近一个月简历）工具契约**：
   - **极简入参 JSON Schema**：`type: "object"`, `additionalProperties: false`，仅包含 1 个可选字段 `keyword`（`type: "string"`, `minLength: 1`, `maxLength: 100`，按候选人姓名、应聘岗位或技能摘要做大小写不敏感匹配）；传空对象 `{}` 即查询近一个月全部可见简历（不提供日期、部门、状态或条数等复杂参数）；
   - **固定近一个月时间窗**：服务端统一按 `Asia/Shanghai` 当前日期 `today` 计算闭区间 `[today.minusDays(30), today]`，任何投递日期早于 `today.minusDays(30)` 或晚于 `today` 的记录一律过滤排除，结果按 `appliedDate` 降序、`resumeId` 升序稳定返回；
   - **角色与部门级数据范围（`DataScope`）强隔离**：
     - `ToolMeta.requiredRoles = Set.of("MANAGER", "HRBP", "ADMIN")`（普通员工 `EMPLOYEE` 不可发现、不可调用）；
     - 部门授权范围计算：`ADMIN` 可见全公司所有部门投递简历；`HRBP` 可见 `HrmsGateway.hrbpScope(actor.rlzyId()).deptIds()` 分管部门集合；`MANAGER` 可见本人所属部门 `actor.deptId()`（若调用人同时拥有多个角色，取其已授权部门集合的并集）；
   - **候选人隐私列级脱敏**：敏感级别标记为 `Sensitivity.L2`，候选人原始手机号必须在输出前统一经 `FieldMask` 掩码（如 `138****5678`），**严禁**向大模型上下文、MCP 响应或日志输出候选人完整手机号或身份证号。

---

## 9. HR 制度检索设计（Elasticsearch 7.x + 无 Embedding 原生 BM25 / 混合双模检索）

1. **基于 Spring `ElasticsearchOperations` / `ElasticsearchTemplate` 的 ES 7.x 适配（`Es7VectorStore`）**：
   - 统一引入 `spring-boot-starter-data-elasticsearch`（支持 `spring.elasticsearch.username` / `password` X-Pack Basic Auth 认证），注入 `ElasticsearchOperations`（`ElasticsearchTemplate`）与其他企业内网项目保持一致的 Template 调用方式（**严禁**使用 Spring AI 官方 `ElasticsearchVectorStore`）；
   - **ES 7.x 跨代协议头兼容**：由于 Spring Boot 3.5 绑定的 Spring Data Elasticsearch 5.5 底层基于 ES 8 客户端，必须在客户端构建层（`RestClientBuilderCustomizer`）统一注入默认兼容头 `Accept: application/vnd.elasticsearch+json; compatible-with=7` 与 `Content-Type: application/vnd.elasticsearch+json; compatible-with=7`（保留 `_bulk` 的 `application/x-ndjson` 行边界并完整透传 Basic Auth `Authorization` 头），确保与开启安全认证的内网 ES 7.x 集群无缝通信；
   - 物理索引 `astra_policy_chunks_v1`，读写走别名 `astra_policy_chunks`；通过 `ElasticsearchOperations` 完成索引/别名初始化与节点分词器自动探测：优先 `ik_max_word` -> 次选 `smartcn` -> 兜底 `standard`。
2. **支持 `bm25`（内网无 Embedding 默认）与 `hybrid` 双检索模式（`astra.es7.retrieval-mode`）**：
   - **模式一：`bm25`（纯 ES 7.x 原生增强全文检索，零外部 Embedding 接口依赖）**：
     - 针对企业内网暂未开放 Embedding 服务接口的场景，当配置 `astra.es7.retrieval-mode=bm25` 时，应用启动、制度文档上传切块与重索引**完全不调用 `EmbeddingAdapter` / 远程 `/v1/embeddings`**，文档切块写入 ES 时不强制填充 `embedding` 向量字段（索引 Mapping 仍可保留可选的 `dense_vector` 字段定义以便未来平滑演进）；
     - 检索阶段依赖“**大模型工具入参检索词专业改写 + 角色权限前置过滤（`visibility` + `category`）+ ES 7 增强多字段 BM25**”（`bool.must` 使用 `multi_match` `doc_title^3, section_path^2, content^1`，同时 `bool.should` 叠加 `match_phrase` 连续词组高权重加分），直接取 Top 5 返回制度名称、章节路径与版本号。
   - **模式二：`hybrid`（通用 Embedding 向量 + BM25 + RRF 混合检索）**：
     - 当配置 `astra.es7.retrieval-mode=hybrid` 且存在可用 `EmbeddingAdapter` 时，校验维度 `dims <= 2048`（ES 7 `dense_vector` 硬上限）及非零范数；
     - 先按用户角色过滤 `visibility`（`ALL / MANAGER / HR`）与文档分类 `category`；
     - 向量路使用 `StringQuery`（ES 7.x 原生 `script_score` DSL 执行 `cosineSimilarity(params.query_vector, 'embedding') + 1.0`，严禁用 ES 8 顶层 `knn`）取 Top 20，关键词路执行增强 BM25 取 Top 20，应用层按 RRF（$k=60$）融合重排取 Top 5。
   - **平滑切换能力**：未来公司内网开放智能平台 Embedding 服务（协议服务码 `3010`）或挂载离线模型后，仅需将配置改为 `hybrid` 并在管理后台制度库点击“重索引”，无需改动任何表结构或业务代码。

---

## 10. 审批组与人工协同工作流（后台可配）

1. **后台全自主配置**：
   - `approval_groups` + `approval_group_members`（存审批人 `rlzy_id`，后台支持调 `HrmsGateway` 按姓名/工号搜人添加）；
   - `approval_rules`：支持按 `(agent_id, tool_name, requester_dept_id)` 优先级路由至对应审批组，配置有效期（默认 24h）与 `forbid_self_approval`（默认禁止自批）；
   - **完整性强校验**：任何已启用的 `outward` 写工具（含代码工具与后台新增的声明式 HTTP 写工具）必须有可用审批规则覆盖，否则拒绝发布启用。
2. **挂起与唤醒流程**：
   - 命中审批时写 `decision/state(rev=1, status=PENDING)` -> 会话写 `turn/end(parked)` 释放工作线程与数据库租约 -> 事务提交后通过 Redis `StringRedisTemplate` 发布通知向在线审批组成员推送红点提醒；
   - 组内任一成员点击“同意/驳回” -> 乐观锁（`expectedRevision=1`）更新为 `rev=2` -> 事务提交后通过 Redis Pub/Sub 广播唤醒信号触发 `SessionRunner.wake(sessionKey)` -> 任意空闲 Pod 抢占租约，**严格加载该回合启动时锁定的 `pinnedAgentRevision` 快照**执行获批工具并让模型输出最终单号。

---

## 11. GaussDB 完整 Schema（无外键）与 3 个月数据保留机制

### 11.1 GaussDB 505（集中式 `A` 模式）适配原则与初始化策略
1. **移除 Flyway，采用幂等 SQL 脚本初始化**：
   - 不引入任何 Flyway 依赖；核心表定义于 `classpath:schema/astra-schema.sql`，Mock HRMS 种子表定义于 `classpath:schema/mock-hrms-schema.sql`；
   - 提供配置项 `astra.db.init-schema: ${ASTRA_DB_INIT_SCHEMA:true}`：开发与自动化测试环境默认开启，启动时通过 Spring JDBC 脚本工具幂等建表；企业内网生产环境可设为 `false`，直接提取脚本交由 DBA 审核执行。
2. **全库严禁物理外键（Zero Foreign Keys）**：
   - 所有表定义中**严禁出现 `REFERENCES`、`FOREIGN KEY` 及 `ON DELETE CASCADE`**；
   - 关联完整性与级联清理由应用层在同一个数据库事务内显式维护。
3. **GaussDB 505 `A` 模式（Oracle 兼容模式）五大避坑铁律**：
   - **空字符串等价 `NULL` 防护**：在 `A` 模式下，插入 `''` 会被数据库自动存为 `NULL`。凡业务上可能传空字符串的文本列（如 `changelog`、`description`、`answer_reason` 等）取消 `NOT NULL` 约束并在 Java 读取侧将 `null` 兜底还原为 `""`；主键列（如 `cost_daily.dept_id`）在 Java 写入前必须非空白兜底（如 `"(unknown)"`）；SQL 中**严禁**写 `col = ''`、`col <> ''` 或 `NULLIF(col, '')`，一律使用 `IS NULL` / `IS NOT NULL`。
   - **纯日期字段禁用 `DATE` 类型**：`A` 模式下的 `DATE` 等价于带时分秒的 `TIMESTAMP(0)`。所有纯日期列（`stat_date`、`start_date`、`end_date`、`work_date`、`pay_month`）统一定义为 **`VARCHAR(10)`**（固定存储 ISO 格式 `'YYYY-MM-DD'`，月份固定为 `'YYYY-MM-01'`）。
   - **JSON 与数组列统一使用 `TEXT` 存储**：移除 `JSONB`、`BIGINT[]`、`TEXT[]` 列类型及 `PGobject` / `Connection.createArrayOf` 调用，全部使用 `TEXT` 存储标准 JSON 字符串，通过标准 `setString / getString` + Jackson `TypeHandler` 映射；**严禁**在 SQL 中使用 `@>`、`->`、`->>`、`::JSONB`、`TO_JSONB`、`JSONB_AGG` 等 JSON 运算符（需用于 SQL 过滤的寄存器状态位如 `pending`、`entry_kind` 直接提取为普通标量列）。
   - **零 PG 高版本专属语法**：**严禁**使用 `INSERT ... ON CONFLICT`、`WITH ... AS MATERIALIZED`、`FOR UPDATE ... SKIP LOCKED`、`PG_NOTIFY`、`LISTEN` 及 PG 11+ 内置 `SHA256()` 函数；幂等写入与更新统一在事务/锁保护下使用标准 `UPDATE` + `INSERT`（或预查幂等）实现。
   - **用量实时汇总替代数据库复杂视图**：原依赖 JSONB 正则提取的 `astra_usage_ledger_entries` 视图彻底移除，`cost_daily` 由应用层在追加 `turn/start`（非 `approval-resume`）与 `cost/ledger` 事件的**同一个数据库事务**内直接按上海时区业务日（`'YYYY-MM-DD'`）执行标准 `UPDATE`（若影响行数为 0 则 `INSERT`，并发唯一键冲突回退 `UPDATE`）原子累加。

### 11.2 核心数据库表结构（`astra-schema.sql`，23 张表，零外键）

```sql
-- ============================================================
-- 1. 会话主表与分布式写租约（无物理外键）
-- ============================================================
CREATE TABLE IF NOT EXISTS sessions (
    session_key          VARCHAR(64)  PRIMARY KEY,
    owner_rlzy_id        VARCHAR(64)  NOT NULL,
    owner_name           VARCHAR(128) NOT NULL,
    owner_dept_id        VARCHAR(64),
    agent_id             VARCHAR(64)  NOT NULL,
    last_agent_revision  INT          NOT NULL,                  -- 最近一次回合使用的 Agent 版本号
    loop_id              VARCHAR(64)  NOT NULL DEFAULT 'astra.default',
    loop_version         VARCHAR(32)  NOT NULL DEFAULT '1.0.0',
    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
    status               VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE', -- ACTIVE | CLOSED | FAULTED
    run_state            VARCHAR(16)  NOT NULL DEFAULT 'IDLE',   -- IDLE | RUNNING | PARKED
    head_seq             BIGINT       NOT NULL DEFAULT 0,
    head_digest          CHAR(64),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_activity_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sessions_owner_activity ON sessions (owner_rlzy_id, last_activity_at DESC);
CREATE INDEX IF NOT EXISTS idx_sessions_retention      ON sessions (last_activity_at);
CREATE INDEX IF NOT EXISTS idx_sessions_run_state      ON sessions (run_state);

CREATE TABLE IF NOT EXISTS writer_leases (
    session_key VARCHAR(64)  PRIMARY KEY,
    holder_pod  VARCHAR(128) NOT NULL,
    generation  BIGINT       NOT NULL DEFAULT 1,
    acquired_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_writer_leases_expires ON writer_leases (expires_at);

-- ============================================================
-- 2. 核心事件账本、寄存器投影（含标量状态列）与请求留痕包
-- ============================================================
CREATE TABLE IF NOT EXISTS events (
    session_key       VARCHAR(64)  NOT NULL,
    seq               BIGINT       NOT NULL,
    type              VARCHAR(64)  NOT NULL,
    lane              VARCHAR(32)  NOT NULL DEFAULT 'main',
    origin            VARCHAR(16)  NOT NULL,
    trust             VARCHAR(16)  NOT NULL,
    register          VARCHAR(64),
    register_key      VARCHAR(128),
    source_seqs       TEXT,                                      -- JSON 数组字符串，如 "[1,2]"
    ignorable         BOOLEAN      NOT NULL DEFAULT FALSE,
    data              TEXT         NOT NULL,                     -- JSON 对象字符串
    details_enc       BYTEA,
    ui_details_digest CHAR(64),
    actor             TEXT         NOT NULL,                     -- Actor JSON 字符串
    at                TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    integrity_mode    VARCHAR(16)  NOT NULL,                     -- ANCHOR | CHAIN
    previous_digest   CHAR(64),
    digest            CHAR(64)     NOT NULL,
    PRIMARY KEY (session_key, seq)
);
CREATE INDEX IF NOT EXISTS idx_events_session_type ON events (session_key, type, seq);

CREATE TABLE IF NOT EXISTS registers (
    session_key  VARCHAR(64)  NOT NULL,
    register     VARCHAR(64)  NOT NULL,                          -- op.state | inbox | decision/state | budget.state | plan.items | x/core/uncertain-effect-fence
    register_key VARCHAR(128) NOT NULL,
    seq          BIGINT       NOT NULL,
    value        TEXT         NOT NULL,                          -- JSON 字符串
    pending      BOOLEAN      NOT NULL DEFAULT FALSE,            -- 冗余标量列：替代 JSONB @> '{"pending":true}' 查询
    entry_kind   VARCHAR(32),                                    -- 冗余标量列：替代 JSONB ->> 'kind' 查询（如 PROMPT / STEER / FOLLOW_UP）
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (session_key, register, register_key)
);
CREATE INDEX IF NOT EXISTS idx_registers_session_pending ON registers (session_key, register, pending);

CREATE TABLE IF NOT EXISTS content_blobs (
    sha256_hex   CHAR(64)     PRIMARY KEY,
    kind         VARCHAR(32)  NOT NULL,                          -- PROMPT_SECTIONS | TOOL_SCHEMAS
    payload      TEXT         NOT NULL,                          -- JSON 字符串
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_content_blobs_seen ON content_blobs (last_seen_at);

CREATE TABLE IF NOT EXISTS inbox_commands (
    client_id    VARCHAR(64) NOT NULL,
    command_id   VARCHAR(64) NOT NULL,
    session_key  VARCHAR(64) NOT NULL,
    accepted_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (client_id, command_id)
);
CREATE INDEX IF NOT EXISTS idx_inbox_commands_session  ON inbox_commands (session_key);
CREATE INDEX IF NOT EXISTS idx_inbox_commands_accepted ON inbox_commands (accepted_at);

-- ============================================================
-- 3. 插件状态、版本化 Skill、声明式 HTTP 工具与 Agent 不可变版本库
-- ============================================================
CREATE TABLE IF NOT EXISTS plugin_states (
    plugin_id   VARCHAR(64)  PRIMARY KEY,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by  VARCHAR(64)  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS skills (
    skill_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    source_type     VARCHAR(16)  NOT NULL DEFAULT 'ADMIN',       -- BUILTIN | ADMIN
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      TEXT,                                        -- 未发布草稿 JSON
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS skill_revisions (
    skill_id        VARCHAR(64)   NOT NULL,
    revision_no     INT           NOT NULL,
    description     VARCHAR(1024),                               -- 兼容 A 模式空串，Java 层 null 转 ""
    markdown_body   TEXT          NOT NULL,
    activation_mode VARCHAR(16)   NOT NULL DEFAULT 'ON_DEMAND',  -- ALWAYS | ON_DEMAND
    content_sha256  CHAR(64)      NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)   NOT NULL,
    published_at    TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (skill_id, revision_no)
);

CREATE TABLE IF NOT EXISTS declarative_tools (
    tool_name       VARCHAR(64)  PRIMARY KEY,                    -- 强制前缀 ext_hr_
    display_name    VARCHAR(128) NOT NULL,
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      TEXT,                                        -- 草稿配置 JSON
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS declarative_tool_revisions (
    tool_name       VARCHAR(64)  NOT NULL,
    revision_no     INT          NOT NULL,
    description     TEXT,
    input_schema    TEXT         NOT NULL,                       -- JSON 字符串
    meta_spec       TEXT         NOT NULL,                       -- JSON 字符串
    http_spec       TEXT         NOT NULL,                       -- JSON 字符串
    policy_hash     CHAR(64)     NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)  NOT NULL,
    published_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tool_name, revision_no)
);

CREATE TABLE IF NOT EXISTS agents (
    agent_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    description     VARCHAR(512),
    allowed_roles   TEXT         NOT NULL,                       -- JSON 字符串数组，如 "[\"EMPLOYEE\",\"MANAGER\"]"
    active_revision INT          NOT NULL DEFAULT 1,
    draft_config    TEXT,                                        -- 草稿 JSON
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS agent_revisions (
    agent_id               VARCHAR(64)  NOT NULL,
    revision_no            INT          NOT NULL,
    primary_model          VARCHAR(128) NOT NULL,
    fast_model             VARCHAR(128),
    compaction_model       VARCHAR(128),
    persona_prompt         TEXT         NOT NULL,
    prompt_sha256          CHAR(64)     NOT NULL,
    static_prompt_sections TEXT,                                 -- 静态提示词分段原文及摘要 JSON
    bound_skills           TEXT         NOT NULL,                -- JSON 数组
    tool_snapshots         TEXT         NOT NULL,                -- 冻结的可调用工具完整清单 JSON
    toolset_fingerprint    CHAR(64)     NOT NULL,
    max_steps_per_turn     INT          NOT NULL DEFAULT 8,
    max_tokens_per_turn    INT          NOT NULL DEFAULT 32000,
    context_window         INT          NOT NULL DEFAULT 32000,
    streaming_enabled      BOOLEAN      NOT NULL DEFAULT TRUE,
    changelog              VARCHAR(512),                         -- 允许为空（兼容 A 模式空串转 NULL）
    published_by           VARCHAR(64)  NOT NULL,
    published_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (agent_id, revision_no)
);

-- ============================================================
-- 4. 审批组、待办投影、制度文档、统计、审计与任务锁
-- ============================================================
CREATE TABLE IF NOT EXISTS approval_groups (
    group_id    VARCHAR(64)  PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    description VARCHAR(512),
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by  VARCHAR(64)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS approval_group_members (
    group_id   VARCHAR(64)  NOT NULL,
    rlzy_id    VARCHAR(64)  NOT NULL,
    user_name  VARCHAR(128) NOT NULL,
    dept_name  VARCHAR(128),
    added_by   VARCHAR(64)  NOT NULL,
    added_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, rlzy_id)
);
CREATE INDEX IF NOT EXISTS idx_approval_member_rlzy ON approval_group_members (rlzy_id);

CREATE TABLE IF NOT EXISTS approval_rules (
    rule_id              VARCHAR(64) PRIMARY KEY,
    priority             INT         NOT NULL DEFAULT 100,
    agent_id             VARCHAR(64),
    tool_name            VARCHAR(64),
    requester_dept_id    VARCHAR(64),
    group_id             VARCHAR(64) NOT NULL,
    expires_in_hours     INT         NOT NULL DEFAULT 24,
    forbid_self_approval BOOLEAN     NOT NULL DEFAULT TRUE,
    enabled              BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by           VARCHAR(64) NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_approval_rules_priority ON approval_rules (enabled, priority ASC);
CREATE INDEX IF NOT EXISTS idx_approval_rules_group    ON approval_rules (group_id);

CREATE TABLE IF NOT EXISTS decisions_index (
    decision_id          VARCHAR(64)  PRIMARY KEY,
    session_key          VARCHAR(64)  NOT NULL,
    turn_no              INT          NOT NULL,
    pinned_agent_rev     INT          NOT NULL,
    kind                 VARCHAR(32)  NOT NULL,                  -- TOOL_APPROVAL | UNKNOWN_OUTCOME
    group_id             VARCHAR(64)  NOT NULL,
    requester_rlzy_id    VARCHAR(64)  NOT NULL,
    requester_name       VARCHAR(128) NOT NULL,
    requester_dept_name  VARCHAR(128),
    agent_id             VARCHAR(64)  NOT NULL,
    tool_name            VARCHAR(64)  NOT NULL,
    tool_use_id          VARCHAR(64)  NOT NULL,
    summary              TEXT         NOT NULL,
    args_preview         TEXT         NOT NULL,                  -- JSON 字符串
    forbid_self_approval BOOLEAN      NOT NULL DEFAULT TRUE,
    revision             INT          NOT NULL DEFAULT 1,
    status               VARCHAR(24)  NOT NULL,                  -- PENDING | APPROVED | REJECTED | EXPIRED | CONSUMED
    answered_by_rlzy_id  VARCHAR(64),
    answered_by_name     VARCHAR(128),
    answer_reason        VARCHAR(512),
    answered_at          TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ  NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_decisions_session      ON decisions_index (session_key);
CREATE INDEX IF NOT EXISTS idx_decisions_group_status ON decisions_index (group_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_decisions_expires      ON decisions_index (status, expires_at);

CREATE TABLE IF NOT EXISTS policy_documents (
    doc_id         VARCHAR(64)  PRIMARY KEY,
    title          VARCHAR(256) NOT NULL,
    category       VARCHAR(64)  NOT NULL,
    visibility     VARCHAR(32)  NOT NULL DEFAULT 'ALL',
    version        VARCHAR(32)  NOT NULL,
    raw_content    TEXT         NOT NULL,
    index_status   VARCHAR(24)  NOT NULL DEFAULT 'PENDING',
    chunk_count    INT          NOT NULL DEFAULT 0,
    error_message  TEXT,
    uploaded_by    VARCHAR(64)  NOT NULL,
    uploaded_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS cost_daily (
    stat_date     VARCHAR(10)  NOT NULL,                         -- ISO 日期 'YYYY-MM-DD'，规避 A 模式 DATE 带时分秒
    dept_id       VARCHAR(64)  NOT NULL,                         -- 空部门统一兜底为 '(unknown)'
    agent_id      VARCHAR(64)  NOT NULL,
    model         VARCHAR(128) NOT NULL,
    turn_count    BIGINT       NOT NULL DEFAULT 0,
    input_tokens  BIGINT       NOT NULL DEFAULT 0,
    output_tokens BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (stat_date, dept_id, agent_id, model)
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id            BIGSERIAL    PRIMARY KEY,
    actor_rlzy_id VARCHAR(64)  NOT NULL,
    action        VARCHAR(64)  NOT NULL,
    target_type   VARCHAR(64)  NOT NULL,
    target_id     VARCHAR(128) NOT NULL,
    detail        TEXT         NOT NULL,                         -- JSON 字符串
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_audit_logs_created ON audit_logs (created_at DESC);

CREATE TABLE IF NOT EXISTS shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);

-- ============================================================
-- 5. 受控 MCP Server 场景暴露开关与调用审计（v1.5 升级为按场景暴露，无物理外键）
-- ============================================================
CREATE TABLE IF NOT EXISTS mcp_scene_exposures (
    agent_id   VARCHAR(64)  PRIMARY KEY,                         -- 对应 agents.agent_id（场景标识）
    enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_by VARCHAR(64)  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS mcp_call_audits (
    id          BIGSERIAL    PRIMARY KEY,
    trace_id    VARCHAR(64)  NOT NULL,
    agent_id    VARCHAR(64)  NOT NULL,                           -- 调用命中的场景标识（对应 POST /mcp/{agentId}）
    rlzy_id     VARCHAR(64)  NOT NULL,
    dept_id     VARCHAR(64),
    tool_name   VARCHAR(64)  NOT NULL,
    read_only   BOOLEAN      NOT NULL,
    outcome     VARCHAR(32)  NOT NULL,                           -- SUCCESS | REJECTED | PARKED | FAILED
    error_code  VARCHAR(64),
    session_key VARCHAR(64),                                     -- 写操作进入账本会话时记录关联 session_key
    decision_id VARCHAR(64),                                     -- 触发审批挂起时记录关联 decision_id
    duration_ms BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_created ON mcp_call_audits (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_agent   ON mcp_call_audits (agent_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_actor   ON mcp_call_audits (rlzy_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_tool    ON mcp_call_audits (tool_name, created_at DESC);
```

*(注：`mock-hrms-schema.sql` 中的 8 张 `mock_hrms_*` 表同样移除全部 `REFERENCES` 外键，`start_date / end_date / work_date / pay_month` 统一改为 `VARCHAR(10)`，`arguments` 改为 `TEXT`。)*

### 11.3 3 个月（90 天）保留期清理规则（应用层显式事务级联）
- 每日凌晨 `02:15`（`ShedLock` 互斥）按批锁定已静止且超过 90 天未活动的 `sessions`（含普通对话会话与已完结的 `loop_id = 'astra.mcp'` 会话），**在同一个数据库事务内由 MyBatis 显式依次删除子表记录**（`writer_leases` -> `inbox_commands` -> `decisions_index` -> `registers` -> `events`），最后删除 `sessions` 主表行（不依赖数据库物理级联删除）；同时回收 `last_seen_at` 超过 90 天且无活跃会话引用的 `content_blobs`、超 90 天的 `audit_logs` 以及超 90 天的 `mcp_call_audits`；
- **配置与版本资产永久保留**：`agents / agent_revisions`、`skills / skill_revisions`、`declarative_tools / declarative_tool_revisions`、`mcp_scene_exposures`、`policy_documents`、`approval_groups / rules` 以及部门级脱敏汇总表 `cost_daily` 不受 90 天会话清理影响。

---

## 12. REST 与多副本 SSE 接口契约

### 12.1 对话、审批与审计接口
- `GET /api/v1/me`：当前 `rlzy_id` 身份、角色、可用 Agent（含当前 `activeRevision`）、**已启用的模型档位列表 `modelProviders: [{providerId, label, model}]` 及 `defaultModelProvider`**、审批组待办角标；
- `GET /api/v1/me/stream?rlzy_id=`：用户级 SSE 提醒流；
- `POST /api/v1/sessions` & `GET /api/v1/sessions` & `GET /api/v1/sessions/{id}`：会话创建与查询；
- `POST /api/v1/sessions/{id}/messages`：支持 `{text, kind: "PROMPT"|"STEER"|"FOLLOW_UP", modelProvider, clientId, commandId}`，写入 `inbox` 并异步唤醒（`modelProvider` 可选，在新回合开启时锁定该模型档位；未传或为空时采用服务端 `default-provider`）；
- `POST /api/v1/sessions/{id}/cancel`：中断当前运行回合；
- `GET /api/v1/sessions/{id}/stream?after=0&rlzy_id=`：基于 Redis Pub/Sub（`StringRedisTemplate`） + 账本游标补齐的多副本实时 SSE 流；
- `GET /api/v1/sessions/{id}/timeline`：会话前端渲染投影；
- `GET /api/v1/sessions/{id}/details/{seq}`：仅限本人解密查看 L4 工资单等敏感卡片；
- `GET /api/v1/sessions/{id}/trace`：完整事件链、哈希校验结果、每次推理锁定的 `agentRevision`、点击展开查看单步渲染后的分段 System Prompt 与暴露的工具 Schema（从 `content_blobs` 读取），支持任意两步推理 Diff 对比；
- `GET /api/v1/approvals` & `POST /api/v1/approvals/{decisionId}/answer`：审批组待办与同意/驳回。

### 12.2 插件、声明式工具与版本控制管理接口（v1.1 新增）

| 模块 | 接口路径 | 说明 |
| --- | --- | --- |
| **插件中心** | `GET /api/v1/admin/plugins`<br>`POST /api/v1/admin/plugins/{pluginId}/toggle` | 查看全部代码插件（`AstraPlugin`）版本、包含工具清单，一键启停插件 |
| **声明式 HTTP 工具** | `GET/POST /api/v1/admin/declarative-tools`<br>`PUT /api/v1/admin/declarative-tools/{name}/draft`<br>`POST /api/v1/admin/declarative-tools/{name}/publish`<br>`POST /api/v1/admin/declarative-tools/{name}/rollback` | 零代码创建/编辑 HRMS HTTP API 工具草稿、在线连通性试调、发布不可变新版本、回滚历史版本 |
| **Skill 技能库** | `GET/POST /api/v1/admin/skills`<br>`PUT /api/v1/admin/skills/{id}/draft`<br>`POST /api/v1/admin/skills/{id}/publish`<br>`POST /api/v1/admin/skills/{id}/rollback` | 编写业务 SOP 技能草稿、发布新版本、查看历史版本 Diff、一键回滚 |
| **场景编排与提示词版本** | `GET/POST /api/v1/admin/agents`<br>`PUT /api/v1/admin/agents/{id}/draft`（支持 `expectedUpdatedAt` 防多人编辑冲突）<br>`POST /api/v1/admin/agents/{id}/preview-prompt`（实时预览拼接后的分段提示词与工具表）<br>`POST /api/v1/admin/agents/{id}/publish`（冻结生成新 `AgentRevision`）<br>`GET /api/v1/admin/agents/{id}/revisions` & `/diff?from=2&to=3`<br>`POST /api/v1/admin/agents/{id}/rollback`（切换 `active_revision` 指针） | 完整的场景提示词与工具集草稿保存、分段预览、发布上线、版本历史对比与秒级回滚（底层路径与表结构保持 `agents` 兼容，界面统一呈现为“场景编排”） |
| **审批组/制度/对账** | `/api/v1/admin/approval-groups`、`/approval-rules`、`/policy-documents`、`/reconcile/{decisionId}`、`/usage`、`/audit` | 审批组配置、ES7 制度上传与重索引、未知结果人工对账、审计与统计 |
| **MCP 场景暴露管理（v1.5）** | `GET /api/v1/admin/mcp/scenes`<br>`PUT /api/v1/admin/mcp/scenes/{agentId}/exposure`<br>`GET /api/v1/admin/mcp/audits` | 查看全部场景及其专属 MCP 端点路径（`/mcp/{agentId}`）、生效版本、允许角色、包含工具的风险/敏感度元数据与当前 MCP 暴露开关；按场景切换允许 MCP 暴露（开启时在同一审批配置事务互斥锁内校验场景已启用发布且其所有写工具均具备可用审批兜底规则，记 `audit_logs`）；支持按 `agentId`（场景）、`rlzy_id`、`toolName`、`outcome` 分页查询脱敏 MCP 调用审计 |

### 12.3 MCP Server 按场景对外协议契约（v1.4 新增，v1.5 升级为分场景端点）

- **协议端点与认证**：
  - 端点：**`POST /mcp/{agentId}`**（无状态 Streamable HTTP，JSON-RPC 2.0，基础前缀由 `astra.mcp.endpoint` 配置，默认 `/mcp`；访问裸 `/mcp`、多层子路径或不存在的 `{agentId}` 返回 HTTP `404`）；
  - 身份传递：调用方在 HTTP Header 携带 `X-Rlzy-Id: <rlzy_id>`（或 Query `?rlzy_id=<rlzy_id>`），由 `RlzyIdentityFilter` 统一校验并绑定可信 `Actor` 与 `DataScope`；未携带或身份无效直接返回 HTTP `401`（`E_FORBIDDEN`）。
- **支持的 MCP 方法**：
  1. `initialize` / `notifications/initialized` / `ping`：对已存在场景 `{agentId}` 遵循 MCP Streamable HTTP 规范返回服务名 `hrms-astra`、版本及 `tools` capability；
  2. `tools/list`：当目标场景已开启 MCP 暴露（`mcp_scene_exposures.enabled = true`）、场景已启用发布（`agents.enabled = true`）且当前 `rlzy_id` 角色满足场景 `allowed_roles` 时，动态返回该场景当前 `active_revision` 绑定的工具中底层插件/声明式工具仍启用且角色满足 `ToolMeta.requiredRoles`（写工具需具备覆盖该 `agentId` 的审批兜底）的工具列表；若存在可见写工具或本人在该场景下存在历史 MCP 审批单，自动附带 `astra_approval_status_get`（场景未开启暴露或角色不匹配该场景时业务工具列表返回空）；
  3. `tools/call`：
     - **只读工具成功**：返回 `CallToolResult(isError = false, content = [TextContent(jsonOrText)])`（超 `32KB` 自动截断；L4 工资条仅返回固定安全摘要与在 Astra Web 工作台解锁查看的提示，**严禁包含任何具体金额**；候选人简历手机号等隐私字段强制掩码）；
     - **写工具命中审批挂起**：创建 `agent_id = {agentId}`、`loop_id = 'astra.mcp'` 的专属账本会话并返回 `CallToolResult(isError = false, content = [TextContent(json)])`，JSON 结构包含：
       ```json
       {
         "status": "PENDING_APPROVAL",
         "approvalId": "dec_...",
         "sessionKey": "ses_...",
         "agentId": "hr-self-service",
         "toolName": "hr_leave_apply",
         "summary": "【请假申请】...",
         "approvalPath": "/#/approvals",
         "expiresAt": "2026-12-22T..."
       }
       ```
     - **审批状态与回执查询（`astra_approval_status_get`）**：入参 `{ "approvalId": "dec_..." }`（或 `{ "sessionKey": "ses_..." }`），强制同时校验会话 `owner_rlzy_id == actor.rlzyId` **且** `sessions.agent_id == 当前端点 agentId` 后返回最新状态与脱敏回执；
     - **权限/参数/围栏/场景未暴露拦截**：业务校验拒绝（场景未开启 MCP 暴露、场景或工具角色越权、工具不属于当前场景生效版本、`E_DATA_SCOPE`、JSON Schema 不合法、`E_VERIFICATION_REQUIRED` 未知围栏拦截等）统一返回 `CallToolResult(isError = true, content = [TextContent("...")])` 并在 `mcp_call_audits` 记录 `agent_id`、`REJECTED` 与 `errorCode`。

---

## 13. Web 工作台规格设计

1. **智能对话页（按“场景”发起对话）与模型热切换控件**：
   - 左侧会话创建区选择可用**场景**（如 `员工自助场景`、`部门经理场景`、`HRBP 专员场景`、`招聘管理场景`），支持流式输出、运行中发送“补充说明（Steer）”、工具调用折叠进度、审批挂起卡片、制度出处抽屉、L4 工资条安全解锁卡；当旧会话跨版本开启新回合时，展示轻量灰色横幅提示 `已自动切换至场景配置 v4`（注：对话消息流中 AI 回复发言者角色仍显示为 `助手`）；
   - **页面级模型切换按钮（v1.3 新增）**：面向**所有页面访问用户**开放——当后端下发的已启用 `modelProviders` 数量 **`>= 2`** 时，在**独立门户顶部工具栏**以及 **`?embed=1` HRMS 嵌入模式的对话头部操作区**均展示直观的模型切换按钮（显示配置的 `label` 如 `DeepSeek` / `内网智能网关`）；**当配置仅启用 1 个模型（`modelProviders.length <= 1`）时自动隐藏切换按钮**；用户点击切换后，下一条发起新回合的消息自动携带所选 `modelProvider`（若会话当前处于 `RUNNING` 或 `PARKED`，界面轻提示“当前回合已锁定原模型，新选择将在下一回合生效”）。
2. **审批中心页**：实时角标、待办/已办筛选、可读化业务摘要、对话上下文回看、同意/驳回操作。
3. **Trace 与请求检视抽屉（对标 `agnes-harness` Trace + Request Trace）**：
   - 时间轴瀑布流展示每个回合、步骤、工具调用、审批决策及耗时，展示本步锁定的场景版本号（如 `场景 v2`）；
   - 点击任意一次“模型推理”节点，右侧展示 **System Prompt 分段视图（标明每段来源与版本号） / 本步可见 Tools 列表 / Messages / Token 统计**，并支持与同会话上一步或历史版本做高亮文本 Diff。
4. **管理后台（统一采用“场景”概念）**：
   - **场景编排与版本发布台（原“Agent 编排”）**：左侧编辑场景人设提示词、勾选该场景绑定的代码工具/声明式工具、绑定 Skill，右侧实时预览完整分段提示词；顶部提供“保存草稿”、“发布新版本（填 Changelog）”、“历史版本 Diff 与一键回滚”按钮；
   - **插件与工具工厂**：代码插件开关页（同时展示 HR 与招聘 `recruit.resume` 等多业务域插件）+ **可视化声明式 HTTP 工具配置器** + **Skill 编辑器**；
   - **MCP 对外暴露与审计中心（v1.5 升级为纯场景级开关）**：统一列出所有业务场景，直观展示场景名称、标识、专属 MCP 接入地址（`POST /mcp/{agentId}`）、生效版本号、可用角色、该场景绑定的工具清单及风险/敏感级别标签（对写工具标注“需走审批组异步确认”、对 L4 工具标注“仅返回安全摘要，零金额明文”）以及场景级“允许 MCP 暴露”开关；下方脱敏 MCP 调用审计表格支持按**场景（`agentId`）**、`rlzy_id`、工具名、结果状态筛选，写操作可直接关联查看对应审批单/会话状态；
   - **审批组管理（规则编辑中“场景标识”字段替代原“Agent 标识”）/ HR 制度库（ES7）/ 异常对账与用量审计看板**。

---

## 14. Kubernetes 生产部署与高可用方案

- **无状态多副本**：`astra-server` 起步 2 副本，HPA（2~6 副本）+ PDB（`minAvailable: 1`），`eclipse-temurin:17-jre` 非 root 运行；
- **Ingress SSE 配置**：关闭代理缓冲（`proxy-buffering: "off"`），长连接超时 `3600s`；
- **分布式协同**：`ASTRA_POD_NAME` 作为 `writer_leases` 持有者（30s 租约，10s 续期）；Redis Pub/Sub（`StringRedisTemplate` + `RedisMessageListenerContainer`）跨 Pod 实时分发流式片段、新提交事件与审批通知（断线重连后自动执行数据库账本游标补拉与待办重算）；
- **滚动发版零中断**：`SmartLifecycle` 优雅停机——排空当前正在执行的单步（`step`）、主动释放本 Pod 租约、向 SSE 客户端发 `reconnect` 信号由存活 Pod 无缝接管。

---

## 15. 异常恢复矩阵与测试验收标准

| 场景 | 恢复与保障行为 |
| --- | --- |
| 挂起审批期间管理员发布了 Agent 新版本 `v4` | 审批通过后 `approval-resume` 严格读取 `op.state` / `turn-revision-pin` 锁定的旧版 `v3` 跑完当前回合；等回到 `IDLE` 后用户再发下一问开启新回合时自动升级为 `v4` |
| 回合运行中用户突然补充发话（如改请假天数） | 消息先入 `inbox`，等当前工具批次闭合后在步骤边界安全出队转 `user/message`，绝不打乱 `tool_calls` 序列 |
| 写工具超时/宕机导致结果未知 | 先调 `findReceiptByIdempotencyKey` 查单；仍未知则落盘 `unknown` 并激活 `UncertainEffectFence` 围栏阻止大模型擅自重调，同时生成对账单交管理员确认 |
| 大模型连续胡乱传错写工具参数 | 第 2 次 Schema 校验失败后触发 `tool-argument-recovery` 本回合粘性禁用该写工具，保护下游 HRMS |
| 大模型陷入重复查同一接口死循环 / 把工具当文本输出 | `repeat-reminder` 自动注入打断提示；`VerifierT0` 捕获格式偏离自动触发 1 次内部修正 |
| 历史账本记录被数据库直连篡改 | `astra-ledger-jcs-sha256-v1` 哈希链断裂，抛 `E_LEDGER_INTEGRITY`，会话置为 `FAULTED` 只读锁定 |
| 外部 Agent 通过 `POST /mcp/{agentId}` 调用未开启暴露的场景、不属于该场景当前版本的工具，或超出 `rlzy_id` 场景/工具角色与 `DataScope` | 未知 `{agentId}` 直接返回 `404`；未暴露或角色不匹配的场景 `tools/list` 不披露业务工具；强行 `tools/call` 在产生任何 `effect/intent` 或脏会话前直接拦截返回 `isError=true` 并记 `mcp_call_audits(agent_id, REJECTED)` |
| 外部 Agent 通过 `POST /mcp/{agentId}` 调用写工具触发审批、跨副本唤醒或下游超时 | 创建 `agent_id={agentId}` 且 `loop_id='astra.mcp'` 的专属账本会话（零外部大模型调用，直接复用该场景的审批路由规则）返回 `PENDING_APPROVAL`；审批通过后任意存活 Pod 经 Redis 唤醒执行写工具，超时自动走原幂等键查单与 `UncertainEffectFence` 对账；仅申请人本人在该场景端点可通过 `astra_approval_status_get` 查到最终状态与脱敏回执 |
| 管理员尝试为写工具缺少该场景审批兜底规则的场景开启 MCP 暴露，或删除已被暴露场景依赖的兜底审批规则 | 在同一审批配置互斥锁事务内拒绝变更并提示受影响的工具与场景 `agentId`，杜绝写操作无审批裸奔 |

---

## 16. 试点上线方案与研发里程碑

| 里程碑 | 预计周期 | 交付模块与核心内容 |
| --- | --- | --- |
| **M0：工程骨架与纯内存内核基座** | 第 1–2 周 | `astra-protocol`、`astra-spi`、`astra-ledger`、`astra-core`（含 `op.state`、`inbox`、Effect、围栏、Loop Hygiene、`AgentRevision` 回合锁定）、`astra-loop-default`、`astra-testkit`（纯内存零容器依赖闭环） |
| **M1：关系库存储、双层插件、模型与 ES7 只读闭环** | 第 3–4 周 | `astra-store-db`（幂等无外键建表 + MyBatis + DB 租约锁）、`astra-model-springai`、`astra-search-es7`（Spring `ElasticsearchTemplate`）、`astra-hr`（4 个内置代码插件 + Mock HRMS + L4 薪酬加密）、声明式 HTTP 工具执行器、Skill 加载器、`RlzyIdentityFilter` |
| **M2：审批组、受控写操作与跨副本恢复** | 第 5–6 周 | 后台审批组/规则引擎、请假与补卡写工具、`PARKED` 挂起与跨 Pod Redis Pub/Sub 唤醒、幂等查单与人工对账 |
| **M3：Web 工作台（含插件与版本中心）与 K8s** | 第 7–8 周 | `astra-web`（对话、审批台、带分段 Prompt Diff 的 Trace 视图、Agent/Skill/声明式工具版本发布与回滚后台）、90 天清理、Helm Chart |
| **M4：自研 HRMS 真实接口适配与部门试点** | 第 9–10 周 | 贵方实现 `HttpHrmsGateway`（或直接用后台声明式 HTTP 工具挂载新接口）、导入正式制度文档、种子部门（员工自助 + 请假/补卡）灰度上线 |
| **M5：企业内网基础设施全面适配重构** | 第 11 周 | `astra-store-db` 适配集中式 GaussDB 505（`A` 模式，零物理外键、去 Flyway）、Redis Pub/Sub 跨副本广播、Spring `ElasticsearchTemplate`（`compatible-with=7`） |
| **M6：双配置切换、无 Embedding BM25 与双模型网关热切** | 第 12 周 | Redis `6.2.20`、`local` / `intranet` 双 Profile、ES7 纯原生增强 `bm25` 模式、公司内 `xzAiGateway` 协议适配（独立 SSL 跳过）与前端模型热切 |
| **M7：受控 MCP Server 对外赋能（v1.4）** | 第 13 周 | `astra-mcp` 模块（`spring-ai-starter-mcp-server-webmvc` 无状态 Streamable HTTP）、分层审计记账、写操作异步审批挂起与 `astra_approval_status_get` 轮询闭环 |
| **M8：多业务系统扩展层（`astra-extend` + 招聘）与按场景暴露 MCP（v1.5）** | 第 14 周 | `astra-hr` 重构升级为 `astra-extend`，新增 `com.company.hrms.astra.recruit` 招聘扩展与 `recruit_recent_resumes`（近一个月简历工具，轻量内存 Mock + HTTP 双模式）；全站“助手”统一升级为“xxx场景”并预置 `招聘管理场景`；MCP 升级为按场景独立端点 `POST /mcp/{agentId}` + 后台纯场景级开关与场景审计闭环 |

---

## 17. 附录：配置模板与 `agnes-harness` 源码精确对照表

### 17.1 核心配置模板（`application.yml` + `local` / `intranet` 双 Profile 切换）

通过 `--spring.profiles.active=local`（默认，本地调试）或 `--spring.profiles.active=intranet`（公司内网实机运行）一键切换全套数据库、ES、Redis 与大模型网关配置：

#### （1）公共基座 `application.yml`
```yaml
spring:
  application:
    name: hrms-astra
  profiles:
    active: ${SPRING_PROFILES_ACTIVE:local}
  ai:
    mcp:
      server:
        enabled: ${ASTRA_MCP_ENABLED:true}
        name: hrms-astra
        version: 1.5.0
        protocol: STATELESS
        type: SYNC
        streamable-http:
          mcp-endpoint: ${ASTRA_MCP_ENDPOINT:/mcp}

mybatis:
  mapper-locations: classpath*:mapper/*.xml
  configuration:
    map-underscore-to-camel-case: true

astra:
  pod-name: ${ASTRA_POD_NAME:${HOSTNAME:local-node-1}}
  mcp:
    enabled: ${ASTRA_MCP_ENABLED:true}
    endpoint: ${ASTRA_MCP_ENDPOINT:/mcp}
  identity:
    header-name: X-Rlzy-Id
    param-name: rlzy_id
    signature-verification-enabled: false
    admin-rlzy-ids: ${ASTRA_ADMIN_IDS:RL000001}
  security:
    details-aes-key-base64: ${ASTRA_DETAILS_AES_KEY:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=}
  runtime:
    lease-ttl-seconds: 30
    lease-renew-interval-seconds: 10
    retention-days: 90
    tool-output-max-bytes: 32768
    auto-defer-tool-threshold: 15
```

#### （2）配置文件一：`application-local.yml`（本地 OrbStack 调试环境）
```yaml
spring:
  datasource:
    driver-class-name: com.huawei.gaussdb.jdbc.Driver
    url: ${DB_URL:jdbc:gaussdb://${DB_HOST:localhost}:${DB_PORT:5432}/${DB_NAME:hrms_astra}}
    username: ${DB_USER:astra}
    password: ${DB_PASSWORD:Astra@2026}
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      password: ${REDIS_PASSWORD:}
      database: ${REDIS_DB:0}
  elasticsearch:
    uris: ${astra.es7.uris}
    username: ${ES7_USERNAME:}
    password: ${ES7_PASSWORD:}
    socket-timeout: 10s

astra:
  db:
    init-schema: ${ASTRA_DB_INIT_SCHEMA:true}
  redis:
    channel-prefix: ${ASTRA_REDIS_CHANNEL_PREFIX:astra:notify}
  identity:
    dev-switcher-enabled: ${ASTRA_DEV_SWITCHER:true}
  hrms:
    mode: ${ASTRA_HRMS_MODE:mock}
    base-url: ${HRMS_API_BASE_URL:http://hrms-api.internal.company.com}
    allowed-hosts: ${HRMS_ALLOWED_HOSTS:hrms-api.internal.company.com,localhost}
    timeout-ms: 10000
  recruit:
    mode: ${ASTRA_RECRUIT_MODE:mock}
    base-url: ${RECRUIT_API_BASE_URL:http://recruit-api.internal.company.com}
    allowed-hosts: ${RECRUIT_ALLOWED_HOSTS:recruit-api.internal.company.com,localhost}
    timeout-ms: 10000
  es7:
    uris: ${ES7_URIS:http://localhost:9200}
    index-alias: astra_policy_chunks
    retrieval-mode: ${ASTRA_ES7_RETRIEVAL_MODE:bm25}      # 本地无 Embedding 服务时默认 bm25，有向量网关时可设 hybrid
    embedding-dims: ${LLM_EMBEDDING_DIMS:1024}
  llm:
    default-provider: ${ASTRA_LLM_DEFAULT_PROVIDER:deepseek}
    providers:
      deepseek:
        enabled: ${ASTRA_LLM_DEEPSEEK_ENABLED:true}
        label: ${ASTRA_LLM_DEEPSEEK_LABEL:DeepSeek}
        protocol: openai
        base-url: ${DEEPSEEK_BASE_URL:https://api.deepseek.com}
        completions-path: ${DEEPSEEK_COMPLETIONS_PATH:/chat/completions}
        api-key: ${DEEPSEEK_API_KEY:sk-placeholder}
        model: ${DEEPSEEK_MODEL:deepseek-chat}
        temperature: 0.2
        streaming-enabled: true
        extra-body:
          thinking:
            type: disabled
      intranet:
        enabled: ${ASTRA_LLM_INTRANET_ENABLED:true}
        label: ${ASTRA_LLM_INTRANET_LABEL:内网智能网关}
        protocol: xz-gateway
        base-url: ${XZ_LLM_BASE_URL:https://xz-gateway.internal.company.com}
        chat-path: ${XZ_LLM_CHAT_PATH:/xzgateway/api/v1/chat}
        ssl-skip-verify: ${XZ_LLM_SSL_SKIP_VERIFY:true}
        timeout-ms: ${XZ_LLM_TIMEOUT_MS:55000}
        access-code: ${XZ_LLM_ACCESS_CODE:placeholder-access-code}
        model: ${XZ_LLM_MODEL:DeepSeek_32B_Dense_SFT_A100}
        temperature: ${XZ_LLM_TEMPERATURE:0.7}
        max-completion-tokens: ${XZ_LLM_MAX_TOKENS:2048}
        streaming-enabled: ${XZ_LLM_STREAMING_ENABLED:true}
        include-stream-usage: ${XZ_LLM_INCLUDE_STREAM_USAGE:true}
        tool-message-mode: ${XZ_LLM_TOOL_MESSAGE_MODE:openai_tool}
        headers:
          req-sys-id: ${XZ_LLM_REQ_SYS_ID:Z00375}
          sour-sys-id: ${XZ_LLM_SOUR_SYS_ID:Z00375}
          serv-id: ${XZ_LLM_SERV_ID:1001}
          sub-serv-id: ${XZ_LLM_SUB_SERV_ID:DeepSeek_32B_Dense_SFT_A100}
          biz-scenario: ${XZ_LLM_BIZ_SCENARIO:BIZ_SCENARIO_PLACEHOLDER}
          branch-id: ${XZ_LLM_BRANCH_ID:}
          user-id-type: ${XZ_LLM_USER_ID_TYPE:1}
          info: ${XZ_LLM_INFO:}
          enable-thinking: ${XZ_LLM_ENABLE_THINKING:false}
```

#### （3）配置文件二：`application-intranet.yml`（公司内网实机环境）
```yaml
spring:
  datasource:
    driver-class-name: com.huawei.gaussdb.jdbc.Driver
    url: ${DB_URL:jdbc:gaussdb://xxx.x.x.xx:8000/hrmsdb?serverTimezone=Asia/Shanghai&useUnicode=true&characterEncoding=utf-8&useSSL=false}
    username: ${DB_USER:dbuser}
    password: ${DB_PASSWORD:password}
  data:
    redis:
      host: ${REDIS_HOST:xxx.x.x.xx}
      port: ${REDIS_PORT:6379}
      database: ${REDIS_DB:11}
      password: ${REDIS_PASSWORD:password!}
  elasticsearch:
    uris: ${astra.es7.uris}
    username: ${ES7_USERNAME:elastic}
    password: ${ES7_PASSWORD:password!}
    socket-timeout: 10s

astra:
  db:
    init-schema: ${ASTRA_DB_INIT_SCHEMA:true}
  redis:
    channel-prefix: ${ASTRA_REDIS_CHANNEL_PREFIX:hrms:astra:notify}
  identity:
    dev-switcher-enabled: ${ASTRA_DEV_SWITCHER:true}
  hrms:
    mode: ${ASTRA_HRMS_MODE:mock}
    base-url: ${HRMS_API_BASE_URL:http://hrms-api.internal.company.com}
    allowed-hosts: ${HRMS_ALLOWED_HOSTS:hrms-api.internal.company.com,xxx.x.x.xx,localhost}
    timeout-ms: 10000
  recruit:
    mode: ${ASTRA_RECRUIT_MODE:mock}
    base-url: ${RECRUIT_API_BASE_URL:http://recruit-api.internal.company.com}
    allowed-hosts: ${RECRUIT_ALLOWED_HOSTS:recruit-api.internal.company.com,xxx.x.x.xx,localhost}
    timeout-ms: 10000
  es7:
    uris: ${ES7_URIS:http://xxx.x.x.xx:9200}
    index-alias: astra_policy_chunks
    retrieval-mode: ${ASTRA_ES7_RETRIEVAL_MODE:bm25}      # 内网暂未开放 Embedding 接口，默认使用 ES7 原生增强 BM25
    embedding-dims: ${LLM_EMBEDDING_DIMS:1024}
  llm:
    default-provider: ${ASTRA_LLM_DEFAULT_PROVIDER:intranet}
    providers:
      intranet:
        enabled: ${ASTRA_LLM_INTRANET_ENABLED:true}
        label: ${ASTRA_LLM_INTRANET_LABEL:内网智能网关}
        protocol: xz-gateway
        base-url: ${XZ_LLM_BASE_URL:https://FILL_IN_GATEWAY_HOST_AT_OFFICE}
        chat-path: ${XZ_LLM_CHAT_PATH:/xzgateway/api/v1/chat}
        ssl-skip-verify: ${XZ_LLM_SSL_SKIP_VERIFY:true}
        timeout-ms: ${XZ_LLM_TIMEOUT_MS:55000}
        access-code: ${XZ_LLM_ACCESS_CODE:FILL_IN_ACCESS_CODE_AT_OFFICE}
        model: ${XZ_LLM_MODEL:DeepSeek_32B_Dense_SFT_A100}
        temperature: ${XZ_LLM_TEMPERATURE:0.7}
        max-completion-tokens: ${XZ_LLM_MAX_TOKENS:2048}
        streaming-enabled: ${XZ_LLM_STREAMING_ENABLED:true}
        include-stream-usage: ${XZ_LLM_INCLUDE_STREAM_USAGE:true}
        tool-message-mode: ${XZ_LLM_TOOL_MESSAGE_MODE:openai_tool}
        headers:
          req-sys-id: ${XZ_LLM_REQ_SYS_ID:Z00375}
          sour-sys-id: ${XZ_LLM_SOUR_SYS_ID:Z00375}
          serv-id: ${XZ_LLM_SERV_ID:1001}
          sub-serv-id: ${XZ_LLM_SUB_SERV_ID:DeepSeek_32B_Dense_SFT_A100}
          biz-scenario: ${XZ_LLM_BIZ_SCENARIO:FILL_IN_BIZ_SCENARIO_AT_OFFICE}
          branch-id: ${XZ_LLM_BRANCH_ID:}
          user-id-type: ${XZ_LLM_USER_ID_TYPE:1}
          info: ${XZ_LLM_INFO:}
          enable-thinking: ${XZ_LLM_ENABLE_THINKING:false}
      deepseek:
        enabled: ${ASTRA_LLM_DEEPSEEK_ENABLED:true}
        label: ${ASTRA_LLM_DEEPSEEK_LABEL:DeepSeek}
        protocol: openai
        base-url: ${DEEPSEEK_BASE_URL:https://api.deepseek.com}
        completions-path: ${DEEPSEEK_COMPLETIONS_PATH:/chat/completions}
        api-key: ${DEEPSEEK_API_KEY:sk-placeholder}
        model: ${DEEPSEEK_MODEL:deepseek-chat}
        temperature: 0.2
        streaming-enabled: true
        extra-body:
          thinking:
            type: disabled
```

### 17.2 与 `agnes-harness` 开源仓库源码精确对照表

| Astra 模块与核心组件 | 对应 `agnes-harness` 源码文件 | 对齐关系 |
| --- | --- | --- |
| `JcsCanonicalizer` & `LedgerIntegrityVerifier` | `packages/protocol/src/jcs.ts`<br>`packages/core-ledger/src/log/integrity.ts` | 1:1 复刻 RFC 8785 规范化与 `ANCHOR / CHAIN` SHA-256 哈希链 |
| `Reducer` & `LedgerState` | `packages/core-ledger/src/reduce/reducer.ts`<br>`packages/core-ledger/src/reduce/state.ts` | 纯函数折叠、关系不变量检查与 `taint` 不可信输入传播 |
| `OpState` & `opMark` | `packages/core-common/src/step/op-state.ts`<br>`packages/core-ledger/src/reduce/op-check.ts` | 复刻程序计数器与多工具批次进度恢复校验 |
| `InboxManager` | `packages/core/src/step/inbox.ts` | 复刻 `prompt / steer / follow_up` 安全边界认领出队 |
| `DecisionReducer` & `ApprovalGroupService` | `packages/core-ledger/src/reduce/decision.ts`<br>`packages/core/src/step/decisions.ts` | 保留版本单调推进与单次消费，扩展企业审批组路由 |
| `EffectRuntime` & `UncertainEffectFence` | `packages/core-effects/src/effects/effect.ts`<br>`packages/core/src/execution/turn/unknown-outcome-fence.ts` | 复刻副作用三明治与未知写操作防大模型重调围栏 |
| `VerifierT0` / `RepeatReminder` / `ToolArgRecovery` | `packages/base/extensions/loop-hygiene/src/verifier.ts`<br>`packages/core/src/execution/turn/repeat-reminder.ts`<br>`packages/core/src/step/tool-argument-recovery.ts` | 复刻零成本 T0 停止门、重复调用打断与写工具参数错误粘性熔断 |
| `PromptComposer` & `ContentBlobTrace` | `packages/core/src/request/to-provider.ts`<br>`docs/guide/system-prompt-trace.md` | 复刻分段式提示词组装、前缀哈希稳定化与内容寻址请求留痕 |
| `AstraPlugin` / `DeclarativeHttpTool` / `AgentRevision` | `docs/develop/architecture-plugins.md`<br>`docs/guide/skills.md` | 将原版 Plugin Ladder 与 Generation Pin 转化为适合 Java 多副本的“代码插件 + 零代码 HTTP 工具 + 版本化 Skill + 回合级快照锁定” |
| `DefaultLoopDriver` | `packages/loop-default/src/index.ts` | 复刻无状态五阶段 ReAct 驱动器 |
