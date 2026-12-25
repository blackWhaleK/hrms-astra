# HRMS Astra 架构设计

本文按执行路径解释当前实现。字段和默认值分别以 Java 类型、Mapper、DDL 与启动配置为准。开发步骤见[开发指南](DEVELOPER.md)，回归用例索引见[审核指南](REVIEWER.md)。

[模块](#1-模块边界) · [账本](#2-账本与一致性) · [回合](#3-会话调度) · [版本与模型](#4-场景版本与模型) · [工具](#5-工具执行与恢复) · [人工决策](#6-审批与本人提问) · [权限](#7-身份与数据隔离) · [业务扩展](#8-业务扩展) · [检索](#9-制度检索) · [工作区](#10-个人工作区) · [REST 与 SSE](#11-工作台接口) · [MCP](#12-场景级-mcp) · [存储](#13-存储与生命周期)

## 1 模块边界

[父 POM](../pom.xml) 管理 Java 17、Spring Boot 3.5.9、Spring AI 1.1.2 和 12 个 Maven 模块。[Vue 工作台](../astra-web/package.json)独立构建，由 [server 的 web Profile](../astra-server/pom.xml)复制到可执行 JAR。

| 代码入口 | 职责 |
| --- | --- |
| [astra-protocol](../astra-protocol/src/main/java/com/company/hrms/astra/protocol) | JDK 与 Jackson。领域记录、事件名、错误码、规范化、摘要与认证加密。 |
| [astra-spi](../astra-spi/src/main/java/com/company/hrms/astra/spi) · [astra-ledger](../astra-ledger/src/main/java/com/company/hrms/astra/ledger) | 两者各自仅依赖 protocol。前者定义插件、工具、循环、模型和 HRMS 端口，后者实现事件归约、验链和投影。 |
| [astra-core](../astra-core/src/main/java/com/company/hrms/astra/core) | 依赖上述三模块和 networknt JSON Schema 校验器，负责回合、模型请求、决策和工具执行。无 Spring 或存储客户端。 |
| [astra-loop-default](../astra-loop-default/src/main/java/com/company/hrms/astra/loop/defaultloop) · [astra-testkit](../astra-testkit/src/test) | 默认驱动按账本阶段推进。测试套件用内存账本、脚本模型和故障注入验证完整回合。 |
| [astra-store-db](../astra-store-db/src/main/java/com/company/hrms/astra/store/db) | GaussDB、MyBatis XML、租约、扩展目录、审批路由、审计、Redis 通知。 |
| [astra-model-springai](../astra-model-springai/src/main/java/com/company/hrms/astra/model/springai) · [astra-search-es7](../astra-search-es7/src/main/java/com/company/hrms/astra/search/es7) | 模型路由及适配、独立向量端口、ES7 制度索引与召回。 |
| [astra-extend](../astra-extend/src/main/java/com/company/hrms/astra) | HR、招聘、工作区插件及其网关、预置场景与版本绑定。 |
| [astra-server](../astra-server/src/main/java/com/company/hrms/astra/server) · [astra-mcp](../astra-mcp/src/main/java/com/company/hrms/astra/mcp) | `AstraServerApplication` 装配 REST、SSE、后台调度和运维任务。MCP 模块提供无状态传输与工具分派。 |

## 2 账本与一致性

会话以 `sessionKey` 标识。`session/start` 固定所有者和场景。事件按会话内连续 `seq` 排列，包含来源、可信度、关联事件和可选寄存器定位。完整类型见 [EventTypes](../astra-protocol/src/main/java/com/company/hrms/astra/protocol/EventTypes.java)。

1. **追加**　`SessionJournal` 构造批次。[DbEventStore](../astra-store-db/src/main/java/com/company/hrms/astra/store/db/DbEventStore.java) 在事务中锁定会话，检查预期链头序号，持租约驱动时同时核验租约。`PreparedAppend` 先在内存逐条试算，`Reducer` 不做 IO、不原地修改旧状态。决策修订、事件关系或 `op.state` 不一致时拒绝提交。未知且不可忽略的事件报 `E_UNKNOWN_EVENT`。
2. **验链**　[LedgerHashChain](../astra-protocol/src/main/java/com/company/hrms/astra/protocol/LedgerHashChain.java) 显式投影字段，对 RFC 8785 JCS 规范化结果计算 SHA-256。首行 `ANCHOR` 含 `legacyThroughSeq=0`，后续 `CHAIN` 含 `previousDigest`。受保护明细只以密文摘要入链。
3. **提交**　同一事务写入事件、寄存器、命令去重记录、决策索引、用量和会话链头。数据库投影用于调度和查询。Redis 在提交后通知其他副本，消息丢失可从数据库补读。
4. **重放**　`LedgerSnapshot.restore` 校验会话、序号、摘要和链头，重放后对比寄存器。`TimelineProjector` 提供对话投影，`TraceProjector` 结合请求内容快照重建单步视图。校验失败时停止使用相应数据，见[轨迹处理](#轨迹与界面)。

## 3 会话调度

Web 请求提交命令后即返回。[SessionRunner](../astra-server/src/main/java/com/company/hrms/astra/server/runtime/SessionRunner.java) 处理唤醒并定期扫描 [可运行会话](../astra-store-db/src/main/resources/mapper/SessionMapper.xml)，解析所有者权限，取得写租约后驱动 `SessionRuntime`。租约默认有效 30 秒，每 10 秒续租，写入时核对持有者、代次和有效期。挂起、完成或退出时释放。

| 运行态 | 进入和离开条件 |
| --- | --- |
| `IDLE` | 无活跃或挂起回合。按序认领一条 `PROMPT` 或 `FOLLOW_UP`，记录用户消息并开启新回合。 |
| `RUNNING` | `op.state` 保存回合、步骤、场景修订、模型、控制信号及当前阶段。结束后可继续消费排队命令。 |
| `PARKED` | 审批或本人提问待答。写 `step/end` 和 `turn/end`，保留挂起步骤，清空活跃程序计数器。先处理挂起再取新输入。 |

[DefaultLoopDriver](../astra-loop-default/src/main/java/com/company/hrms/astra/loop/defaultloop/DefaultLoopDriver.java) 根据 `OpState.PhaseKind` 选择下一步。

- `CHECKPOINT` 可领取一条 `STEER` 补充本轮上下文，检查 `maxSteps`，超限以 `step-budget` 结束。
- `MODEL` 记录请求，处理助手消息和有序工具调用。无调用时可正常结束，有调用则进入 `TOOLS`。模型异常转 `FAILURE`，以 `model-failure` 结束。`COMPACTION` 由 `requestCompaction()` 在检查点显式开启，后续历史按压缩摘要边界构造。
- `TOOLS` 按模型给出的顺序处理首个未完成调用，用 `toolUseId` 关联结果。批次区分 `pending`、`awaiting_approval` 和 `completed`。批次完成后再回检查点。取消只标记活跃回合，未产生意图的调用跳过，已有意图优先恢复。
- 作答或业务审批到期后，`TurnLifecycle.resume` 写入 `trigger=approval-resume`，重开原回合、原步骤，恢复同一工具批次和快照。挂起期间排队的 `FOLLOW_UP` 留到下一回合。

## 4 场景版本与模型

### 4.1 发布与回合锁定

场景沿用 `agents / agent_id`。管理端草稿以 `expectedUpdatedAt` 控制并发。发布时 [HrExtensionCatalog](../astra-extend/src/main/java/com/company/hrms/astra/hr/revision/HrExtensionCatalog.java) 解析工具和 Skill 修订，冻结来源、Schema、策略、提示词等，生成指纹。回滚切换 `active_revision`。`RevisionTools.pinned` 按快照读取精确实现，缺失报 `E_SEAM_MISSING`，快照不一致报 `E_LEDGER_INTEGRITY`。Web 已发布修订可继续使用冻结绑定，MCP 还检查底层当前启停状态。

新回合由 `RevisionPinResolver` 选当前修订，`turn/start` 锁定 `agentRevision` 和 `ModelPin(modelProvider, model, streamingEnabled)`。有档位时用其模型和流式设置。入队时拒绝未知档位，排队后选项失效可在开轮时回退默认档位并标记 `modelFallback`。仍不可用则拒绝该命令，不把内容送入模型。运行、插话及审批恢复期间沿用原快照。

### 4.2 请求与模型适配

- `PromptComposer` 按内核安全、场景角色、插件与技能、运行时上下文组装提示词。前缀摘要排除动态上下文。按角色筛选后，`DEFERRED` 及可见数超过 15 时的 `AUTO` 工具延迟披露。`tool_describe` 与 `skill_load` 的结果从本回合下一步生效。
- 请求前写 `request/header`、`request/sent`。分段文本与工具 Schema 由 `content_blobs` 按摘要定位。`ModelHistory` 只取工具结果摘要。`VerifierT0` 对截断或误作正文的工具调用每轮最多纠正一次。收到用量时 `cost/ledger` 与响应处理一起提交。通过验收并落账的正文才发布增量。
- `RoutingModelAdapter` 启动时装配 `astra.llm.providers`。OpenAI 兼容档位显式设 `internalToolExecutionEnabled(false)`，`SchemaToolCallback.call()` 抛异常。禁止框架自动执行工具、托管对话记忆或绕开内核注入检索结果。
- `XzGatewayModelAdapter` 使用独立 `HttpClient`，默认路径 `/xzgateway/api/v1/chat`。外部头 `userId` 取调用人 `rlzyId`，固定按 `Asia/Shanghai` 时区生成 `reqDate`/`reqTime` 并以 122 位随机流水号生成 `reqSeqNo`/`globSeqNo` 避免跨日和跨副本碰撞。支持 `openai_tool` 与 `user_envelope`（内网模型不兼容 `role=tool` 或严格校验 `user/assistant` 交替时切为 `XZ_LLM_TOOL_MESSAGE_MODE=user_envelope`）、流式与非流式、`tool_calls` 与 `function_call`。响应校验及安全分支见 `XzChatResponse`。两个应用 Profile 的 `ssl-skip-verify` 默认开启，仅限该专属客户端，不修改 JVM 全局 TLS。Helm 默认值另见[部署说明](../deploy/helm/README.md)。

## 5 工具执行与恢复

[ToolBatchRunner](../astra-core/src/main/java/com/company/hrms/astra/core/ToolBatchRunner.java) 先检查本步实际披露的工具，再由 `ToolGate` 校验冻结绑定、角色、禁用状态、对象 Schema、目标人员与部门、未知结果围栏。写工具按回合和工具名累计连续参数错误，校验成功清零，默认连续两次失败后本轮禁用。拒绝结果带错误码，不能产生新写意图。

| [ToolMeta](../astra-spi/src/main/java/com/company/hrms/astra/spi/tool/ToolMeta.java) 分级 | 只读 / 重放声明 | 执行语义 |
| --- | --- | --- |
| `NONE` | 是 / `SAFE` | 直接执行，失败记工具错误。 |
| `INTERACTIVE` | 是 / `SAFE` | 产生 `USER_QUESTION`。本人回答或跳过后回填工具结果。 |
| `LOCAL` | 否 / `IDEMPOTENT` | 先记意图，按原键恢复本地操作，异常直接结算失败。 |
| `OUTWARD` | 否 / `IDEMPOTENT` 或 `NEVER` | 需业务审批。未结算的外写只能核验原单。 |

旧快照没有 `effectKind` 时按 `readOnly` 推导为 `NONE` 或 `OUTWARD`。普通工具结果通过 `ToolOutputGuard`，不可信内容转义并加数据边界，含边界与提醒共限 32 KiB UTF-8。相同工具和参数连续返回相同的非 L4 成功结果时，`RepeatReminder` 在第 3、5、8 次提醒。

### 两次提交之间的故障

1. [EffectRuntime](../astra-core/src/main/java/com/company/hrms/astra/core/EffectRuntime.java) 用 `SHA-256(JCS([sessionKey, tool/call 的 seq]))` 生成 `effectId`。先提交 `effect/intent`。外写同批消费批准结果并保存对账路由，随后才调用下游。返回后在同一事务提交 `effect/settled` 和 `tool/result`。
2. 明确未落单的标准 HRMS 拒绝记 `failed`。其他外写异常或重启遇到未结算意图，按原键调用 `findReceiptByIdempotencyKey`。确认回执记 `ok`。查不到、查单失败或没有查单端口，记 `unknown`，同时写 `UNKNOWN_OUTCOME` 和围栏，不换键重发。
3. `UncertainEffectFence` 按工具名和补齐 `target_rlzy_id` 的参数摘要阻断本会话相同申请。可由声明在 `verifiesTools` 的同目标成功只读核验或管理员对账解除。MCP 在建会话前另按本人跨会话检查围栏。

## 6 审批与本人提问

[ApprovalMapper.xml](../astra-store-db/src/main/resources/mapper/ApprovalMapper.xml) 按场景、工具、申请部门匹配规则，空维度通配。先选匹配维度最具体者，再按 `priority`、`rule_id` 升序取第一条。规则和组都须启用，期限为正且有有效成员。

`DbApprovalStore` 在启动及配置变更时校验外写覆盖。场景需要适用该工具且不限定申请部门的兜底规则。已启用的声明式外写工具即使尚未绑定场景，也要通过目录兜底检查。审批配置和扩展目录共享事务锁，避免发布与撤销最后一条规则并发通过。缺口由 `missingApprovalCoverage` 返回。

[DecisionService](../astra-core/src/main/java/com/company/hrms/astra/core/DecisionService.java) 写 `decision/state`，以 `decisionId` 和递增修订控制并发。三类决策分开查询和作答。

| 类型 | 谁能处理 | 回合与结果 |
| --- | --- | --- |
| `TOOL_APPROVAL` | 创建时冻结的候选人与当前启用组成员的交集。按规则限制自批，核对修订和有效期。 | 挂起。`PENDING` 可转 `APPROVED`、`REJECTED` 或 `EXPIRED`。批准随写意图转 `CONSUMED`，驳回或超时只记拒绝。 |
| `USER_QUESTION` | 仅会话本人。校验题号、选项、单多选和自定义回答。 | 挂起。回答随结果消费，跳过记 `REJECTED`。两者均按不可信工具结果续跑。无业务审批待办，调度器不会按审批期限自动代答。 |
| `UNKNOWN_OUTCOME` | 管理员提交修订、理由和 `CONFIRMED_CREATED` 或 `CONFIRMED_NOT_CREATED`，遵守自批限制。 | 保留防重围栏，无需挂起回合。人工核实后提交决策、解除对应围栏并留审计。 |

## 7 身份与数据隔离

### 7.1 身份入口

[RlzyIdentityFilter](../astra-server/src/main/java/com/company/hrms/astra/server/identity/RlzyIdentityFilter.java) 覆盖 `/api/v1/` 和启用的 MCP 路径。优先读 `X-Rlzy-Id`，仅缺头时回退到 `rlzy_id`。空白、控制字符、超过 64 字符或目录查无此人返回 401。管理路径要求 `ADMIN`。签名校验尚未实现，开启 `signature-verification-enabled` 会返回 503 和 `E_SEAM_MISSING`。

服务依赖上游认证。网关须拒绝未认证请求，覆盖客户端身份头并防止绕过网关直连。开发自举 `GET /api/v1/me/dev-identities` 可匿名访问，只有开发开关开启、HRMS 为 `mock` 且使用 `MockHrmsGateway` 时才提供身份列表。

### 7.2 行列权限与薪酬

- `IdentityDirectory` 缓存身份和范围，写入后 5 分钟过期。`ASTRA_ADMIN_IDS` 在上游角色上追加管理员。范围依次选择管理员全域、HRBP 授权部门、经理本人及下属、普通员工本人。`DataScope.DeptSet` 对未知员工归属拒绝访问。
- `ToolGate.requireScope` 默认目标为调用人。入职查目标部门，调岗同时查人员与目标部门。列表和汇总还依赖业务网关按调用人裁剪。字段处理见 `FieldMask`。会话读取校验本人，加载历史时再核对首事件的所有者和场景。
- L4 工资条仅允许本人查询，包括管理员。`ToolDef` 强制 `ToolResult.confidential(...)` 或空结果的固定摘要。`ToolResults` 用 AES-256-GCM 加密明细，认证附加数据为 `JCS([sessionKey, seq])`，密文存 `events.details_enc`。仅本人详情接口按事件解密。工资明细不进入模型、SSE、Trace、MCP 或浏览器持久存储。

## 8 业务扩展

[HrDefaultAgents](../astra-extend/src/main/java/com/company/hrms/astra/hr/revision/HrDefaultAgents.java) 预置 `hr-self-service`、`hr-manager-copilot`、`hr-bp-workbench` 和 `recruit-talent`。模拟模式下按审批覆盖装入标准写工具，工作区工具由场景另行绑定。下表列出可注册的 7 个插件、31 个工具，具体可用范围看生效修订和调用人。

| 插件 | 工具 |
| --- | --- |
| `hrms.profile` | `hr_my_profile`、`hr_org_tree`、`hr_employee_search`、`hr_employee_profile`、`hr_headcount_report`。外写有 `hr_contact_update`、`hr_onboarding_create`、`hr_transfer_apply`。 |
| `hrms.attendance` | `hr_leave_balance`、`hr_leave_records`、`hr_attendance_records`、`hr_team_overview`。外写有 `hr_leave_apply`、`hr_attendance_correction_apply`。 |
| `hrms.payroll` · `hrms.policy` | `hr_payslip`、`hr_policy_search`，分别由薪酬和制度插件提供。 |
| `recruit.resume` | `recruit_recent_resumes` |
| `workspace.files` | `file_list`、`file_read`、`file_search`、`table_query`、`file_present`。本地写有 `file_write`、`file_edit`、`file_delete`、`file_move`、`file_copy`。 |
| `workspace.common` | `todo_write`、`calc_eval`、`ui_render`，以及交互提问 `ask_user_question`。 |

**HRMS**　`ASTRA_HRMS_MODE` 选择数据库模拟网关或[标准 HTTP 网关](hrms-http-integration.md)。标准外写传递 `Idempotency-Key`。模拟 HRMS 使用独立种子表。

**声明式 HTTP 工具**　[DeclarativeHttpToolExecutor](../astra-extend/src/main/java/com/company/hrms/astra/hr/http/DeclarativeHttpToolExecutor.java) 只接受 `ext_hr_` 前缀、GET 或 POST，限制 HRMS 基址与主机，禁止重定向。模板绑定可信身份，响应经 `HttpResponseProjection` 裁剪。禁止破坏性操作、交互和 L4。外写只能用 POST，携原幂等键，无标准查单映射。GET 试调须通过角色与路径校验才发出请求，POST 试调只渲染请求。

**招聘**　独立 `ASTRA_RECRUIT_MODE` 默认使用内存数据，HTTP 模式访问 `POST /resumes/recent`。[RecruitResumePlugin](../astra-extend/src/main/java/com/company/hrms/astra/recruit/plugin/RecruitResumePlugin.java) 按上海日期查询从今天减 30 天到今天的闭区间，按投递日期降序、简历 ID 升序。可选 `keyword` 匹配姓名、岗位和技能。经理本部门与 HRBP 管辖部门取并集，管理员全域。空范围不请求上游。`ResumeSummary` 再次掩码手机号并清理自由文本中的敏感号码。

## 9 制度检索

`policy_documents` 保存制度，`PolicyChunker` 切块，`PolicyIndexSynchronizer` 同步 ES7。客户端通过 Spring Data `ElasticsearchOperations` 使用 `compatible-with=7`，可配置 Basic Auth。查询先按角色对应的 `visibility` 与可选 `category` 过滤，响应再校验。`HrPolicyPlugin` 还会核对数据库已索引的文档版本和可见级别，排除旧命中并返回出处。

- 默认 `bm25` 由 `PolicyEmbeddingImportFilter` 排除 OpenAI Embedding 自动配置。标题、章节、正文权重为 3、2、1，并叠加短语加权。入库和查询均无需向量服务。
- `hybrid` 使用真实向量，按 [Es7PolicyQueries](../astra-search-es7/src/main/java/com/company/hrms/astra/search/es7/Es7PolicyQueries.java) 走词法与 `dense_vector` 两路，向量用 ES7 `script_score` 计算余弦相似度加一。应用层用 RRF 合并。切换时核对向量服务、维数并重建制度索引。

## 10 个人工作区

[UserSandbox](../astra-extend/src/main/java/com/company/hrms/astra/workspace/sandbox/UserSandbox.java) 在 `ASTRA_WORKSPACE_ROOT` 下按本人 `rlzyId` 隔离，工作区标识须匹配 `[A-Za-z0-9_-]{1,64}`。默认本地 `./data/workspace`，内网 `/mnt/sfs/astra-workspace`。文件接口和工具共用相对路径检查，拒绝路径穿越、符号链接与内部保留目录访问。写操作在进程内锁和用户文件锁内核算配额。多副本需共用支持文件锁和原子改名的卷。

- 上传支持 TXT、MD、JSON、CSV、XLSX、DOCX 和 PDF。默认单文件 20 MiB、整次请求 25 MiB、单次工具写入 10 MiB、每人 1 GiB。Tomcat 的 32 MiB 是拒绝请求后的丢弃上限。调整上传限制时同步核对 multipart、业务字节上限和 Ingress。
- `WorkspaceDocuments` 和格式读取器负责解析。CSV 在线预览传 `sheet=CSV` 按逻辑记录分页，`file_read` 仍按文本行读取。附件只将路径、名称、大小与格式写入消息。实际读取或搜索的正文可随工具结果进入模型与账本。
- `LocalEffectLedger` 以 `effectId` 记录操作进度与回执，在 `.astra/effects` 中识别重入。删除移到 `.trash`。生成文件后由 `file_present` 显式交付。
- `todo_write` 提交完整计划。`calc_eval` 执行十进制计算。`ask_user_question` 每次 1 至 4 题，每题 2 至 6 个选项。`ui_render` 通过 `ViewValidator` 校验 `chart`、`metrics`、`table` 或 `raw_echarts` 声明。

## 11 工作台接口

下表路径相对 `/api/v1`，`{id}` 为 `sessionKey`。请求和响应字段以 [session](../astra-server/src/main/java/com/company/hrms/astra/server/session)、[approval](../astra-server/src/main/java/com/company/hrms/astra/server/approval)、[workspace](../astra-server/src/main/java/com/company/hrms/astra/server/workspace) 和 [admin](../astra-server/src/main/java/com/company/hrms/astra/server/admin) 控制器的记录类型为准。

| 入口 | 契约要点 |
| --- | --- |
| `GET /me` · `GET /me/stream` | 返回身份、角色、范围、可见场景、模型档位和待办数。用户级 SSE 以 `pending_approvals` 更新角标。 |
| `POST /sessions` · `GET /sessions` | 以 `agentId` 和可选 `title` 创建会话，返回 201。列表按最近活动倒序，仅含本人 `astra.default` 会话，支持 `limit / offset`。 |
| `GET /sessions/{id}` | 返回本人会话摘要。追加 `/timeline`、`/trace`、`/details/{seq}` 分别读对话、轨迹和受保护明细。 |
| `POST /sessions/{id}/messages` | 必传 `clientId`、`commandId`。提供 `text` 或非空 `attachments`，可同时传，附件最多 20 个本人文件相对路径。可选 `modelProvider` 和 `kind`，后者空闲时默认 `PROMPT`，其余默认 `FOLLOW_UP`。返回 202 与 `accepted`。 |
| `POST /sessions/{id}/cancel` | 返回 202 与 `requested`，指示是否已标记活跃回合。 |
| `POST /sessions/{id}/questions/{decisionId}/answer` | 传 `expectedRevision`。`action=ANSWER` 时传 `answers` 或 `freeText` 之一，`SKIP` 不附答案。字段校验见 `QuestionValidation`。 |
| `GET /approvals` · `POST /approvals/{decisionId}/answer` | 按 `PENDING` 或 `COMPLETED` 查业务审批。作答传 `approve`、`expectedRevision` 和可选 `reason`。 |
| `GET /admin/reconcile` · `POST /admin/reconcile/{decisionId}` | 查询未知结果，按 `expectedRevision`、`outcome`、`reason` 提交对账。 |
| `/files` | GET 按 `dir` 列目录，POST 上传 multipart 字段 `file`，DELETE 按 `path` 软删。GET `/files/preview` 和 `/files/content` 按 `path` 预览和下载。预览 `offset` 从 1 开始，可传 `sheet` 和 `limit`。 |

**命令重试**　新命令的 `(clientId, commandId)` 组合须全局唯一，丢失回执时复用原会话和原组合。同会话重复入队返回 `accepted=false`。切换场景需新建会话。工作台等待本人回答时输入框走作答接口，等待业务审批时允许排队。

**事件流**　`GET /sessions/{id}/stream` 取 `after` 和 `Last-Event-ID` 的最大非负值作游标。[SseHub](../astra-server/src/main/java/com/company/hrms/astra/server/stream/SseHub.java) 发送比游标新的 `ledger` 事件，以 `seq` 为事件 ID。`text_delta` 是即时正文增量，重连依据持久事件补拉。跨副本 `RedisBroadcast` 接收账本、正文、唤醒和审批信号，恢复订阅时补读进度、重算待办。代理应关闭 SSE 缓冲。

**管理面**　`/admin/agents`、`/admin/skills` 和 `/admin/declarative-tools` 提供草稿、修订、差异、发布、回滚与启停。场景支持 `preview-prompt`，声明式工具支持 `test`。其余入口包括 `plugins`、`approval-groups`、`approval-rules`、`policy-documents`、`usage`、`audit` 和 `mcp`。

**错误**　[ApiErrors](../astra-server/src/main/java/com/company/hrms/astra/server/web/ApiErrors.java) 返回 `code`、固定 `message`、`traceId` 和可选 `detail`。常见映射为 400 参数或关系错误、403 权限或范围拒绝、409 修订冲突或完整性失败、413 额度超限、503 依赖不可用。入口过滤器生成 `X-Trace-Id`。

### 轨迹与界面

- [Portal.vue](../astra-web/src/Portal.vue) 区分独立工作台和 `?embed=1`。嵌入页必须在 `#` 前提供 `rlzy_id` 并通过 [身份比对](../astra-web/src/portalSession.js)，只开放对话视图。独立门户与嵌入页均支持 `#/chat?session=…&decision=…`（省略 `decision` 只恢复会话，附带时自动定位高亮对应审批卡）；独立门户另支持 `#/trace?session=…` 深链。
- 轨迹按账本重建。加载链或快照失败可返回 409 与 `E_LEDGER_INTEGRITY`，可定位时附 `faultSeq`。投影校验失败也可能返回 `FAILED`。[traceIntegrity.js](../astra-web/src/traceIntegrity.js) 只接受当前会话的 `VERIFIED` 快照，重新校验时清空旧详情。
- 输入、模型、工具泳道共用活跃时间，排除挂起与轮间空闲。单步抽屉按压缩边界展示消息、用量、分段提示词及工具 Schema，可与同会话其他请求比较。用户消息按文本显示，[Markdown 渲染](../astra-web/src/markdown.js) 转义 HTML，图片显示说明，链接限 HTTP、HTTPS、mailto。

## 12 场景级 MCP

[AstraMcpHandler](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/AstraMcpHandler.java) 使用 SDK 无状态 Streamable HTTP。启动类排除自动全局端点，`McpConfiguration` 在 `astra.mcp.enabled` 和 `spring.ai.mcp.server.enabled` 都启用时注册 `POST /mcp/{agentId}`。前缀由 `ASTRA_MCP_ENDPOINT` 指定。每次请求独立解析身份，未知场景返回 404。支持 `initialize`、`ping`、`tools/list` 和 `tools/call`。

1. **开通**　总开关默认开，各场景默认关。管理员 `GET /api/v1/admin/mcp/scenes` 检查场景，向 `PUT /api/v1/admin/mcp/scenes/{agentId}/exposure` 提交 `{"enabled":true}`。要求已启用、已发布且外写有审批兜底。任何冻结绑定属于 `LOCAL` 或 `INTERACTIVE` 都拒绝开通，返回 `blockedTools` 并记拒绝审计。已暴露场景发布、回滚也复核。
2. **披露与调用**　[McpTools](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/McpTools.java) 分别复查场景开关、生效修订、场景和工具角色、底层启停、分级与覆盖。调用另验 Schema 与范围。`NONE`、轮询及预检拒绝只记 `mcp_call_audits`，不创建对话。L4 只给固定摘要和工作台提示。管理员可用 `GET /api/v1/admin/mcp/audits` 按场景等条件查询。
3. **外写**　`McpSessionStarter` 用真实 `agent_id` 和 `loop_id=astra.mcp` 创建专属会话。首事件冻结场景修订与工具快照。`McpBridgeModelAdapter` 在本地生成提议，复用审批和恢复流程，无外部模型调用与用量计费。首次挂起与关联审计同事务，返回 `PENDING_APPROVAL`、`approvalId` 和 `sessionKey`。工作台可查看，不能追加消息、取消或回答本人提问。
4. **查单**　申请人在同一端点调用 `astra_approval_status_get`，至少提供 `approvalId` 或 `sessionKey`，同传须对应同一单。可见外写工具或本人在该场景已有申请时列出轮询工具，关闭场景暴露后仍可查本人的历史申请。[McpApprovalStatus](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/McpApprovalStatus.java) 复核账本归属，区分待批、`REJECTED`、`EXPIRED`、`APPROVED_RUNNING`、`UNCERTAIN_RECONCILIATION`、`COMPLETED` 与 `FAILED`，仅输出允许的回执字段。

### 外部客户端调用要点与排障

- **协议握手与响应解析**：所有请求须经可信网关认证并覆写 `X-Rlzy-Id`（不可多人共用管理员身份或跨人缓存 `tools/list`），同时携带 `Content-Type: application/json` 与 `Accept: application/json, text/event-stream`。按 `initialize` → `notifications/initialized`（HTTP 202 空响应属正常）→ `tools/list` → `tools/call` 调用。**HTTP 200 只表示收到 JSON-RPC 报文**，客户端仍须检查顶层 `error` 与 `result.isError`；普通读结果正文包裹 `<untrusted_tool_data>` 信封，不可假设整段 `text` 为纯 JSON。

| 现象 / 错误码 | 常见原因与排查入口 |
| --- | --- |
| HTTP `404` | MCP 总开关关闭、访问裸前缀/多层子路径，或 `{agentId}` 场景不存在 |
| HTTP `401` / `E_FORBIDDEN` | 缺有效身份（`initialize` 和 `tools/list` 也需身份）；或场景未暴露、未启用、底层工具已停用、角色不同时满足场景与工具要求 |
| 开通暴露返回 `400`（`detail.blockedTools`） | 生效版本绑定了 `LOCAL` 或 `INTERACTIVE` 工具；须另发仅含可暴露工具的新修订 |
| 开通暴露或改审批返回 `409`（`detail.missingApprovalCoverage`） | 场景内 `OUTWARD` 工具缺少不限部门的审批兜底规则 |
| `E_RELATION` | 入参不匹配 `tools/list` 的 `inputSchema`（无参传 `{}`，轮询至少传 `approvalId` 或 `sessionKey` 其一） |
| `E_DATA_SCOPE` | 当前调用人无权访问目标人员或部门 |
| `E_VERIFICATION_REQUIRED` | 上一笔相同申请结果未知、围栏尚未解除，须查单或转管理员对账 |
| 返回文本含 `[truncated]` | 工具输出超 32 KiB UTF-8 截断上限，须缩小查询范围或分页 |

排障时可对照响应头 `X-Trace-Id` 与 `mcp_call_audits.trace_id`；身份过滤器拦截的请求发生在进入工具前，不写调用审计。

## 13 存储与生命周期

本地使用 [openGauss 5.1 A 模式、Redis 6.2.20、ES 7.17.24](../docker-compose.yml)。GaussDB 使用 `gaussdbjdbc`，全库无物理外键。`DbStoreAutoConfiguration` 在 `ASTRA_DB_INIT_SCHEMA=true` 时依次运行 [MCP 升级](../astra-store-db/src/main/resources/schema/upgrade-mcp-v1.4-to-v1.5.sql)、[核心表](../astra-store-db/src/main/resources/schema/astra-schema.sql)、[模拟表](../astra-store-db/src/main/resources/schema/mock-hrms-schema.sql)。升级会删除旧工具授权表，历史审计补 `astra.mcp`，需重新核准场景开关。

| 数据 | 主要表与维护入口 |
| --- | --- |
| 会话与恢复 | `sessions`、`events`、`registers`、`inbox_commands`、`writer_leases`、`decisions_index`、`content_blobs`。事务和投影见[账本](#2-账本与一致性)。 |
| 版本与配置 | `agents`、`skills`、`declarative_tools` 及各自修订表，另有 `plugin_states`、审批组、成员、规则、制度和场景暴露表。精确列与索引查核心 DDL。 |
| 审计与用量 | `audit_logs` 记录管理变更，`mcp_call_audits` 记录外部调用。`DailyUsage` 按上海业务日、部门、场景、实际模型累加 `cost_daily`，续跑不重复计轮次。 |

[RetentionJob](../astra-server/src/main/java/com/company/hrms/astra/server/runtime/RetentionJob.java) 使用 `shedlock` 协调副本。默认上海时间每天 02:15 运行，保留 90 天。会话按最后活动时间筛选，锁定后再次检查，按批次在同一事务先删子表再删会话。

- [RetentionMapper.xml](../astra-store-db/src/main/resources/mapper/RetentionMapper.xml) 排除运行中、有效租约、待消费输入、未解围栏、未决对账和挂起且尚有未消费业务审批的会话。单独等待 `USER_QUESTION` 不在审批豁免条件内。
- 另清理过期的两类审计和无请求头引用的过期内容。场景修订、配置、制度和用量汇总保留。
- 数据库清理提交后，再在用户写锁内巡检工作区。有效文件按修改时间，回收站按移入时间默认保留 7 天。`WorkspaceRetention` 对操作标记保留 90 天，对孤立临时文件保留 24 小时，保护仍待改名的文件。

[公共配置](../astra-server/src/main/resources/application.yml) 定义探针、管理端口、保留周期及请求限制。多副本部署、Secret、健康检查和 RWX 共享卷见 [Helm 说明](../deploy/helm/README.md)。
