# HRMS Astra 架构与代码审查官手册（REVIEWER.md）

> **用途**：供后续新会话中的审查 Agent（Antigravity）快速装载上下文，对 Codex 完成的每个里程碑子任务进行**架构红线、安全不变量、人类可读性与测试质量**把关。

---

## 1. 你的角色与协作边界

在这个项目中，研发采用 **“Codex 编码实现 + 你（Reviewer）独立审查把关”** 的双角色模式：
- **唯一设计基准**：`docs/agnes-java-spec.md`（v1.5 多业务系统扩展层 `astra-extend`、招聘简历扩展与按场景独立端点 MCP 服务版）
- **内网网关契约审查**：《智能平台大模型应用服务接入手册 V1.6》为私有协议，公开版本不附带原文。需要核对时，通过公司内部渠道向项目负责人申请授权副本，仅在本地 `docs/内网模型接口协议.md` 查阅，禁止提交或在审查报告中摘录原文。缺少协议时可按架构规格第 4.2 节审查实现与测试，涉及原文的核对项须标记为待核验。
- **编码规范基准**：`AGENTS.md`
- **进度跟踪看板**：`docs/PROGRESS.md`
- **基本原则**：**默认只审不改**。除非用户明确要求你直接动手修改，否则不要直接改业务代码（避免与另一个终端里的 Codex 产生工作区冲突）；你的职责是精准揪出隐患、实跑测试验真，并生成一段**可直接复制发给 Codex 的修复或推进指令**。
- **本地版本管理职责**：项目的本地 Git 仓库由审查官（Reviewer）统一管理（仅本地 `commit`，不推送远端）。每次 Codex 完成切片并经审查**通过**后，由 Reviewer 负责执行本地 `git add` 与 `git commit` 留存可回滚的基线。

---

## 2. 本机环境已知事实（无需重复探测）

- **工作区路径**：`/Users/Admin/JavaProjects/hrms-astra`（macOS Apple Silicon `arm64`）
- **JDK & Maven**：Temurin JDK `17.0.21.1` + Apache Maven `3.10.2`（Maven 安装在 `/Users/Admin/Library/apache-maven-3.10.2`，调用 `run_command` 跑 `mvn` 若遇沙箱拦截，设置 `BypassSandbox: true` 即可）
- **本地容器**：已安装 `/Applications/OrbStack.app`，本机 Compose 运行 openGauss 5.1.0（`enmotech/opengauss-lite:5.1.0`，`A` 兼容模式，`localhost:5432/hrms_astra`）、Redis `6.2.20`（`redis:6.2.20-alpine`，`localhost:6379`）与 Elasticsearch 7.17.24（`localhost:9200`）。直接执行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 即可跑通全量单元与真库集成测试。
- **已完成里程碑基线**：`M0 ~ M9` 已完成；当前进入 **M10：Web 工作台淡蓝版焕新升级（对齐 `docs/astra-ui/` 设计稿，分 `M10-1`、`M10-2` 两切片交付）**。

---

## 3. 单次审查标准五步 SOP

每次用户让你检查某个任务（如 `M0-2`、`M1-1`）时，严格按以下顺序执行：

1. **核对范围**：读取 `docs/PROGRESS.md` 与 `docs/agnes-java-spec.md` 对应章节，查看本次新增/修改的全部文件清单。
2. **实跑命令验真（绝不轻信文字汇报）**：
   - 运行 `mvn clean test` 确认编译零警告、测试 100% 通过，并核对实际运行的测试类与测试方法数量（警惕 `0 tests` 或因缺少环境变量导致 PG/ES 容器用例被静默跳过的假绿）；
   - 运行 `mvn dependency:tree -pl <当前模块>` 检查是否引入了违规依赖（如 `astra-protocol` 混入 Spring，`astra-core` 混入 Spring / MyBatis / Spring AI / JDBC / Redis / ES，或 `astra-store-db` 残留了 `org.postgresql:postgresql` / `flyway`）。
3. **逐文件精读代码**：对照下方第 4 节《分阶段核心必审清单》与第 5 节《人类可读性卡尺》逐一过筛。
4. **审查单元测试含金量**：检查是否只测了正常路径（Happy Path），必须确认覆盖了**非法状态跃迁、篡改攻击、越权拦截、并发/幂等边界**。
5. **按固定模板输出结论与下一步 Codex 指令**（见第 6 节）。

---

## 4. 分阶段核心必审清单（架构与安全深水区）

### M0 阶段（`protocol` / `spi` / `ledger` / `core` / `loop-default` / `testkit`）
- **`astra-protocol` 密码学与规范化陷阱**：
  - **RFC 8785 JCS 规范化**：对象属性是否严格按 UTF-16 码元序递归排序？浮点数 `-0.0`、`1.0` 尾零与科学计数法是否符合规范？是否去除了全部空白符？
  - **账本哈希链（`astra-ledger-jcs-sha256-v1`）**：`seq=1` 用 `ANCHOR`、`seq>1` 用 `CHAIN`；摘要对比是否使用了**常量时间比较**（`MessageDigest.isEqual`）？`Event.uiDetails` 是否做到了明文不入链、仅以密文 SHA-256（`uiDetailsDigest`）入链？
  - **`AES-256-GCM` 工具**：每次加密是否使用 `SecureRandom` 生成全新的 12 字节随机 IV 并与密文拼接存储？**严禁固定或复用 IV**。
- **`astra-ledger` 纯函数与不变量**：
  - `Reducer.reduce(prev, event)` 是否绝对无 IO、且**绝不原地修改 `prev` 内部的集合**（需返回不可变拷贝）？
  - 非 `ignorable` 的未知事件类型是否抛 `E_UNKNOWN_EVENT`？重复 `turn/start`、无对应 intent 的 `effect/settled`、篡改历史 `DecisionSnapshot.request` 或跳号 `revision` 是否抛 `E_RELATION`？
  - `op.state` 程序计数器对齐校验（`verifyOpCells`）是否完备？
- **`astra-core` & `astra-loop-default` 状态机**：
  - **`inbox` 安全边界**：用户输入是否先入 `inbox` 寄存器，仅在安全的步骤边界（`STEER`）或回合边界（`PROMPT/FOLLOW_UP`）出队转写 `user/message`？（严禁在 `assistant(tool_calls)` 与 `tool/result` 之间强插用户消息）。
  - **副作用三明治与未知围栏**：外部调用前是否必写 `effect/intent`？写工具结果 `unknown` 时是否激活 `UncertainEffectFence` 拦截大模型的同参重复写调用？
  - **循环卫生（Loop Hygiene）**：写工具（`readOnly=false`）参数 Schema 校验连续失败达上限是否本回合粘性禁用，而只读工具永不禁用？是否有重复同参同结果提醒（`[Repeat reminder]`）、`VerifierT0` 停止门、`32KB` 输出截断与 `<untrusted_tool_data>` 包裹？
  - **回合级版本锁定**：`turn/start` 时锁定 `AgentRevision`，`PARKED` 审批恢复期间保持原版本不变，回到 `IDLE` 开启下一回合时是否能平滑切换至最新 `active_revision`？

### M1 & M5 基础设施层（`store-db` / `model-springai` / `search-es7` / `hr` / `server`）
- **GaussDB 505 `A` 模式与禁外键红线**：
  - 全库 DDL（`astra-schema.sql`、`mock-hrms-schema.sql`）是否**100% 零物理外键**（严禁任何 `REFERENCES`、`FOREIGN KEY`、`ON DELETE CASCADE`）且彻底移除了 Flyway？
  - 是否消除了全部 PG 高版本方言（严禁 `ON CONFLICT`、`MATERIALIZED`、`SKIP LOCKED`、`PG_NOTIFY`、`LISTEN`、SQL 层 JSONB 运算符 `@>`/`->`/`->>`、数组列、`PGobject`）？
  - 是否妥善处理了 GaussDB `A` 模式下的**空字符串 `''` 自动转 `NULL`** 与**纯日期使用 `VARCHAR(10)`（`'YYYY-MM-DD'`）规避 `DATE` 带时分秒**？
- **MyBatis + XML 分离红线**：持久层是否统一采用官方原生 `mybatis-spring-boot-starter:3.0.4` 的 `@Mapper` 接口 + `resources/mapper/*.xml` 分离模式（生产 `.java` 文件零业务 SQL 字符串、零手写 `ResultSet` 拆包，统一走标准 `setString/getString` `TypeHandler` + `record` 映射）？XML 中是否 100% 使用 `#{...}` 预编译参数绑定（严禁 `${...}` 拼接）？
- **Spring AI 隔离红线**：`OpenAiChatOptions` 是否强制 `internalToolExecutionEnabled(false)` 且 `streamUsage(true)`？Schema 占位 `ToolCallback.call()` 是否直接抛异常防误调？
- **ES 7.x Spring Template 红线**：`astra-search-es7` 是否统一通过 Spring Data Elasticsearch 的 `ElasticsearchOperations` / `ElasticsearchTemplate` 调用，并配置了 `compatible-with=7` 协议头与 ES 7.x `script_score`（`cosineSimilarity + 1.0` 含零范数向量除零保护）？查询前是否按用户角色过滤了 `visibility`？
- **HR 权限与薪酬机密**：全局人员标识是否严格统一为 `rlzyId` / `rlzy_id`？越权 `target_rlzy_id` 是否在 `effect/intent` 之前被 `DataScope` 拦截？`hr_payslip` 返回给大模型的文本是否**绝对不含任何具体金额数字**？
- **Maven 打包红线**：`spring-boot-maven-plugin` 的 `repackage` 是否**仅存在于 `astra-server/pom.xml`**？

### M2 阶段（审批组 / 受控写操作 / 多副本通知 / 超时查单与人工对账）
- **审批覆盖强校验与跨副本配置锁（`M2-1`）**：
  - 已启用 Agent 绑定的 `outward` 工具及已启用的声明式 HTTP 写工具是否有 `requester_dept_id IS NULL` 可用兜底规则强校验（排除停用规则、停用组与空成员组）？
  - 审批配置变更与扩展发布/启停/回滚是否在同一数据库事务互斥锁下校验覆盖完整性并原子写入 `audit_logs`？非 `mock` 空库首次启动是否无死锁？
- **受控写操作与 `PARKED` 续跑闭环（`M2-2`）**：
  - 越权目标员工或入职/调岗目的部门（`target_dept_id`）是否在创建审批单与 `effect/intent` 前返回 `E_DATA_SCOPE`？
  - 审批作答是否在账本原子更新中同时校验“生成时冻结 `eligible_rlzy_ids` ∩ 当前启用组成员”、`expectedRevision` 乐观锁、过期时间，并对同意与驳回均执行 `forbid_self_approval`？
  - 会话进入 `PARKED` 是否立即释放 `writer_leases`，唤醒后是否严格按回合启动锁定的 `pinnedAgentRevision` 续跑？审批列表与摘要是否隐藏手机号等敏感字段？
- **Redis Pub/Sub 多副本广播与唤醒（`M2-3 / M5`）**：
  - 是否在数据库事务 `afterCommit` 后通过 `StringRedisTemplate` 发布轻量通知，并由 `RedisMessageListenerContainer` 异步分发信号（监听回调不阻塞 Redis IO）？
  - Redis 恢复或订阅建立后是否触发活跃订阅的**账本游标（`seq`）补拉**与用户待办角标重算，确保网络抖动窗口不漏状态？
  - 广播载荷是否严禁包含 L4 薪酬等敏感明文？
  - 监听容器与活跃 SSE 流是否纳入 `SmartLifecycle` 优雅停机？`writer_leases` 写事件事务是否全程使用 `FOR UPDATE` 校验租约 `generation` 与有效期？
- **写操作超时查单与人工对账（`M2-4`）**：
  - 写工具超时或崩溃恢复时是否**只调 `findReceiptByIdempotencyKey` 按原 `effectId` 查单**，严禁再次执行写 handler 或更换幂等键重发？
  - 查单仍未确认时是否原子写入 `effect/settled(unknown)`、激活 `UncertainEffectFence` 拦截同业务目标重复写调用，并生成 `UNKNOWN_OUTCOME` 对账单？
  - 人工对账接口（`/api/v1/admin/reconcile/{decisionId}`）是否校验管理员/对账权限与乐观锁、记录 `audit_logs`，并在确认结果后正确解除围栏与同步账本状态？

### M3 阶段（`astra-web` 工作台 / 管理后台 / 90 天保留清理 / K8s Helm）
- **前端极简少依赖与内网合规（`M3-1`）**：
  - 严格执行 **Vue 3 + 极简少依赖** 路线（纯 JavaScript `<script setup>` + 原生语义化 CSS，**禁止**引入 TypeScript、Element Plus 等重型第三方 UI 组件库及非必要 npm 包，如需构建工具等基础依赖须先遵循 `AGENTS.md` 第 7 节评估确认）；组件职责保持内聚，人员标识严格统一为 `rlzy_id` / `X-Rlzy-Id`。
  - 是否同时支持独立门户与 `?rlzy_id=...&embed=1` HRMS iframe 嵌入模式？开发态身份切换器在非 `mock` 或配置关闭时是否彻底隐藏？
- **对话、审批与 Trace 安全交互（`M3-2 ~ M3-3`）**：
  - L4 工资条是否仅在本人显式点击解锁时请求 `/details/{seq}`，且严禁将解密后的薪酬明文写入 `localStorage` / `sessionStorage`？
  - SSE 断线重连是否携带 `Last-Event-ID` 或 `after` 游标防止重复渲染或丢帧？渲染模型输出与外部工具文本是否防止 XSS 注入？
  - Trace 视图能否准确展示每次模型调用锁定的 `agentRevision`、分段 System Prompt、披露工具集及跨步/跨版本文本 Diff？
- **管理后台、数据留存与生产部署（`M3-4 ~ M3-5`）**：
  - Agent 草稿编辑是否支持 `expectedUpdatedAt` 防多人覆盖？声明式 HTTP 工具管理是否保留 SSRF 白名单、禁重定向与审批覆盖强校验？
  - 90 天保留期清理任务是否有 `ShedLock` 互斥保护、按批（Batch）删除防长事务锁表，且**绝对不误删**永久配置与版本表（`agents`、`skills`、`declarative_tools`、`policy_documents`、`approval_groups/rules`、`cost_daily`）？
  - Helm Chart 是否落实非 root 容器运行、HPA + PDB、Ingress SSE `proxy-buffering: "off"` 与 `3600s` 超时配置？

### M4 阶段（真实自研 HRMS 适配与整体验收）
- **`HttpHrmsGateway` 生产适配红线（`M4-1`）**：
  - 是否基于 `RestClient` + Resilience4j 实现连接/读取超时与熔断隔离，且所有请求统一透传 `X-Rlzy-Id` / `rlzy_id`、写请求强制携带 `Idempotency-Key: <effectId>`？
  - 下游异常分类是否严密：明确的客户端参数/权限拒绝按失败处理，而网络超时、连接重置、`5xx` 等结果不确定错误**必须保留幂等键进入查单与 `UNKNOWN_OUTCOME` 围栏**，严禁盲目当作未落单重发？
  - 网关请求与响应日志是否严格脱敏（不打印手机号、身份证号、银行卡号及薪酬明文）？

### M6 阶段（双 Profile 配置切换 / Redis `6.2.20` / 无 Embedding `BM25` 检索 / 内网模型网关与页面热切换）
- **Redis `6.2.20` 与双 Profile 配置隔离（`M6-1`）**：
  - `docker-compose.yml` 是否已切换为 `redis:6.2.20-alpine` 并实跑容器真库测试（含密码与非 `0` `database` 索引如 `database: 11` 下的连接与 Pub/Sub 唤醒）？
  - `application.yml` + `application-local.yml` + `application-intranet.yml` 是否结构清晰、支持 `--spring.profiles.active=local|intranet` 一键切换？ES 是否完整接入了 `spring.elasticsearch.username/password` Basic Auth 且不与 `compatible-with=7` 拦截器冲突？GaussDB 完整带参 JDBC URL 是否验证兼容？
- **无 Embedding 原生 `BM25` 检索模式（`M6-2`）**：
  - `astra.es7.retrieval-mode=bm25` 时是否**彻底无需 `EmbeddingAdapter` Bean 或远程 `/v1/embeddings` 服务即可正常启动、同步制度、后台编辑重索引并完成 `hr_policy_search`**？
  - 是否严禁通过塞入全零向量或随机假向量“伪装混合检索”，而是干净地执行权限前置过滤（`visibility` + `category`）+ 增强多字段 BM25（含 `match_phrase` 短语加权）？切回 `hybrid` 时原有双路 RRF 测试是否 100% 保持通过？
- **内网 `xzAiGateway` 协议与独立 SSL 跳过（`M6-3`）**：
  - SSL 证书校验跳过是否**严格封装在 `XzGatewayModelAdapter` 专属的 `HttpClient` 实例内**（严禁调用 `SSLContext.setDefault` 影响 DeepSeek 等公网 HTTPS 请求），并用本地自签证书 HTTPS 服务端完成了实测？
  - 15 个公共请求头（含 **`userId` 固定直接取当前会话/调用员工的 `rlzyId`**、`Asia/Shanghai` 时区的 `reqDate`/`reqTime`、当日唯一 `reqSeqNo`/`globSeqNo`、`Authorization: Bearer <AccessCode>`、`enableThinking` 等）是否齐全准确？应答头 `rspCode != "0000"` 及网关异常 JSON 是否正确拦截并脱敏（**绝不泄露 `AccessCode`**）？
  - 请求体是否剔除了未声明的 `"n"` 字段、校验 `temperature` 在 `(0, 1.0]`、按流式开关控制 `stream_options`，并同时兼容 `tool_calls`、`function_call`、`finish_reason=normal|safe`（`flag=1` 安全友好提示）及 `tool-message-mode` 奇偶消息规整？
- **回合级模型锁定与页面切换按钮（`M6-3 ~ M6-4`）**：
  - 所选模型档位配置的 `model` 是否优先覆盖后台 `AgentRevision.primaryModel`（无需逐个改 Agent 版本即可生效）？同一回合运行中及 `PARKED` 审批唤醒续跑期间，是否严格锁定该回合启动时的模型提供方与模型名称，直到回到 `IDLE` 开启下一回合才切换为新选模型？`request/header`（Trace 视图）与 `cost/ledger` / `cost_daily` 是否记录了真实调用的模型？
  - `astra-web` 是否保持零新增重型第三方依赖，面向所有页面用户在**独立门户**与 **`?embed=1` 嵌入模式**下均提供模型切换按钮，且在配置仅启用 1 个模型时自动隐藏该切换按钮？

### M7 阶段（`astra-mcp` 受控 MCP Server / 动态工具开关 / 分层记账 / 异步审批查询与管理后台）
- **无外键存储、审批覆盖强校验与 90 天清理（`M7-1`）**：
  - `astra-schema.sql` 新增的 `mcp_tool_exposures` 与 `mcp_call_audits`（核心表共 23 张）是否 **100% 零物理外键**，且 MyBatis Mapper XML 完全兼容 GaussDB 505 `A` 模式（零 `ON CONFLICT`、零 `''` 空串比较、100% `#{...}` 预编译参数绑定）？
  - 为 `outward` 写工具开启 MCP 暴露时，是否在同一审批配置事务互斥锁下校验存在可用的 `requester_dept_id IS NULL` 兜底审批规则并写入 `audit_logs`？反之，当管理员停用/删除审批组或规则导致已开启 MCP 暴露的写工具失去兜底时，是否同样被强校验拒绝？
  - `RetentionJob` 是否按批清理超 90 天的 `mcp_call_audits`，且永久保留 `mcp_tool_exposures`？
- **`astra-mcp` 依赖边界、无状态 Streamable HTTP 与只读/L4 安全红线（`M7-2`）**：
  - `mvn dependency:tree` 核查：`astra-protocol`、`astra-spi`、`astra-ledger`、`astra-core` 是否依然保持**零 Spring / 零 MCP SDK 依赖**？`spring-boot-maven-plugin` `repackage` 是否依然**仅存在于 `astra-server/pom.xml`**？
  - `RlzyIdentityFilter` 是否完整拦截 `/mcp`（及配置的 MCP 端点路径），缺失或无效 `X-Rlzy-Id` / `rlzy_id` 时直接返回 `401`（`E_FORBIDDEN`），且身份通过 `McpTransportContext` 线程安全传递（严禁全局静态变量串号）？
  - `tools/list` 是否真正做到了**按当前请求 `rlzy_id` 的角色实时动态裁剪 + 后台开关/声明式工具发布零延迟热生效**（而非启动时固定死的全局静态工具表）？
  - 只读 `tools/call` 是否完整经过开关复核、角色校验、JSON Schema 校验、`DataScope` 校验、`FieldMask`、`32KB` 截断，且 **L4 工资条（`hr_payslip`）即使开启 MCP 暴露也绝不返回任何具体薪资金额数字**，同时在 `mcp_call_audits` 脱敏落表（不存储敏感入参/出参明文，不创建空 `sessions`）？
- **写操作 `loop_id='astra.mcp'` 零外部 LLM 审批闭环与本人轮询隔离（`M7-3`）**：
  - 写工具预检失败（未暴露、角色无权、`E_DATA_SCOPE`、非法 Schema）是否在建会话与写 `effect/intent` 前直接拒绝？
  - 预检通过创建的 `loop_id = 'astra.mcp'` 专属账本会话是否使用本地确定性 `McpBridgeModelAdapter`（**全程零远程 DeepSeek / `xzAiGateway` 调用，且绝不污染 `cost_daily` Token 统计**），并在普通对话页 `listOwned` 中过滤避免刷屏，同时保留审批跳链与本人会话/Trace 可见？
  - 命中审批进入 `PARKED` 是否立即返回结构化 `PENDING_APPROVAL`（含 `approvalId`、`sessionKey`）？审批通过后跨副本 Redis 唤醒续跑、写工具超时原幂等键查单、`UncertainEffectFence` 围栏拦截同参重提与管理员人工对账是否全部闭环跑通？
  - `astra_approval_status_get` 是否**严格校验 `owner_rlzy_id == actor.rlzyId`**（严禁员工 B 拿员工 A 的 `approvalId` / `sessionKey` 跨人查询审批状态或业务回执）？
- **`astra-web` 管理后台与全量交付合规（`M7-4`）**：
  - 管理后台 MCP 面板是否保持 Vue 3 纯 JS + 原生 CSS 零新增重型第三方依赖，清晰标注写工具与 L4 工具风险标签，并完成开关切换与脱敏审计筛选？
  - `.env.example`、`application.yml`、`deploy/helm` 是否同步且通过 `helm lint --strict` 与单 JAR `-Pweb` 打包核验？

### M8 阶段（`astra-extend` 多业务扩展层 / `recruit` 近一个月简历扩展 / “场景”概念统一 / 按场景独立端点 `POST /mcp/{agentId}`）
- **`astra-extend` 模块重构与 `recruit` 招聘简历扩展（`M8-1`）**：
  - Maven 子模块与坐标是否干净地从 `astra-hr` 重命名为 `astra-extend`，且 `astra-protocol`、`astra-spi`、`astra-ledger`、`astra-core` 依然保持零反向/框架依赖？
  - `com.company.hrms.astra.recruit` 是否与 `com.company.hrms.astra.hr` 同级并按 `model / gateway / plugin / config` 清晰分层？`astra.recruit.mode=mock | http` 是否符合轻量双模式要求（`MockRecruitGateway` 使用基于注入 `Clock` 的纯内存确定性数据、**零新增数据库模拟表**，`HttpRecruitGateway` 含 `RestClient` + Resilience4j + `allowed-hosts` SSRF 防护 + `X-Rlzy-Id` 透传）？
  - `recruit_recent_resumes` 是否严格遵守极简 Schema（`additionalProperties: false`，仅可选 `keyword`）、固定上海时区 `[today.minusDays(30), today]` 时间窗过滤（排除超 30 天样本）、`MANAGER / HRBP / ADMIN` 角色限制（`EMPLOYEE` 不可见/不可调）、按部门范围隔离（经理本部门、HRBP 分管部门、管理员全量）以及候选人手机号 `FieldMask` 脱敏？
  - 预置名称是否已更新为 `员工自助场景`、`部门经理场景`、`HRBP 专员场景` 并新增 `recruit-talent`（`招聘管理场景`），且对存量库中未手工改名的旧出厂“xxx助手”记录支持幂等平滑改名（不破坏用户自定义名称与历史修订快照）？
- **按场景独立端点 `POST /mcp/{agentId}` 与纯场景级暴露开关（`M8-2`）**：
  - `astra-schema.sql` 是否将暴露表收敛为零物理外键的 `mcp_scene_exposures(agent_id)`，并在 `mcp_call_audits` 增加 `agent_id` 列与索引（保持核心表 23 张、0 外键、GaussDB `A` 模式 100% 兼容，兼容 90 天保留清理）？
  - `POST {astra.mcp.endpoint}/{agentId}` 路由是否严密：未认证请求返回 `401`（`E_FORBIDDEN`），裸 `/mcp`、多层路径或未注册的未知 `{agentId}` 返回 `404`（严禁未知路径字符串写入 `mcp_call_audits`）？
  - `tools/list` 与 `tools/call` 是否严格校验该场景已开启 MCP 暴露（`mcp_scene_exposures.enabled=true`）、场景已启用、调用人角色同时满足场景 `allowed_roles` 与工具 `requiredRoles`，且**仅披露和允许调用该场景当前 `active_revision` 绑定的工具集**（底层插件或声明式工具停用时即时停止披露与执行；L4 工资条严守零金额明文红线）？
  - 开启场景 MCP 暴露及修改审批配置时，是否在同一审批配置事务互斥锁内校验该场景下所有 `outward` 写工具均具备覆盖该 `agentId` 的可用审批兜底规则并记录 `audit_logs`？
  - MCP 写操作创建的专属账本会话是否绑定真实场景 **`agent_id = {agentId}`** + **`loop_id = 'astra.mcp'`**（全程零远程大模型调用、零 `cost_daily` 污染、直接复用该场景审批规则），且 `astra_approval_status_get` 同时强制校验 `owner_rlzy_id == actor.rlzyId` 与 `sessions.agent_id == 当前端点 agentId`（防跨人及跨场景串查）？
- **`astra-web` 全站“场景”文案统一、管理后台场景级 MCP 面板与全量交付（`M8-3`）**：
  - `astra-web` 是否保持零新增重型依赖，将管理后台“场景编排”、对话页场景选择器、审批规则、Trace 版本提示等统一改为“场景”（对话气泡中 AI 发言角色仍保留“助手”），并在 MCP 面板按场景展示开关、专属接入地址 `/mcp/{agentId}`、生效版本工具风险标签及支持按场景筛选审计？
  - 配置模板、Helm Chart、单可执行 JAR（`-Pweb`）打包与项目文档是否全部同步且全量测试 100% 通过？

### M9 & M10 阶段（工作区 14 工具 / 四类 `EffectKind` / SFS 隔离 / `astra-web` 淡蓝版 UI 焕新）
- **四类 `EffectKind`、SFS 沙箱与 MCP 门控（`M9-1 ~ M9-3`）**：
  - 内核四模块是否保持零外部依赖（POI / PDFBox 仅在 `astra-extend`）？`LOCAL` 是否免审批免查单、异常直结 `failed`、崩溃携原 `effectId` 自幂等恢复？`INTERACTIVE` 是否仅限本人作答且不污染审批中心？
  - `UserSandbox` 是否与 `/api/v1/files` 共用防软链/防穿越/配额锁？无状态 MCP 是否在配置锁与运行时双层阻断 `LOCAL / INTERACTIVE` 场景暴露？`Event.uiDetails` 是否严守仅用于 L4 薪酬加密红线？
- **淡蓝版工作台焕新两切片防偏核查（`M10-1 ~ M10-2`）**：
  - **零新增依赖与全站风格统一**：是否零新增 npm 包（仅用原生 CSS 变量与内联 SVG），且独立门户、`?embed=1`（`360/448/560px`）、审批中心、管理后台视觉统一无深浅割裂？
  - **生产能力零退化**：是否默认保留侧栏“审批中心”与实时 `pendingApprovals` 角标、开发态 `IdentitySelect`、L4 工资条按需解锁（零浏览器存储）、业务审批卡跳链高亮、双向防死锁 `QuestionCard`（含已答回显）、制度出处、`ui_render` 四类视图、运行中 `STEER/FOLLOW_UP` 与取消回合？
  - **新交互边界准确性**：首屏直发是否自动建会话并提交消息/双源附件（本机上传 + 引用“我的文件”已有沙箱路径）？用户气泡是否将尾部附件 JSON 渲染为附件胶囊而非裸 JSON？已有会话点击场景是否明确引导开启新对话而非篡改当前 `agentId`？会话内 `对话 | 轨迹` 三泳道与单步抽屉是否 100% 消费真实 `/trace` 账本数据并保留链头哈希与 `FAULTED` 篡改锁定警告（零硬编码假上下文行）？

---

## 5. 人类可读性卡尺（一票否决项）

若出现以下任一情况，即使测试通过也必须指出并要求重构：
1. **职责混杂的上帝类**：不卡机械的单文件/单方法行数上限，但若把权限、状态机、数据库读写、HTTP 调用杂糅在同一个巨无霸类/长方法里导致难以阅读维护，必须要求按职责拆分；
2. **深层嵌套与炫技代码**：方法内深层嵌套未用卫语句提前返回、嵌套三元运算符、超过 3 步的复杂嵌套 Stream Lambda；
3. **参数爆炸与魔法值**：过长参数列表未封装参数对象；事件名、寄存器名、错误码散落硬编码字符串；
4. **违规与坏味道**：空的 `catch` 吞异常、留有 `TODO` 或硬编码假逻辑、注释复读代码废话、日志打印敏感信息（手机号/身份证/工资/API Key）。（注：允许按需合理使用 Lombok）。

---

## 6. 审查报告标准输出格式

每次审查完毕，请简明扼要地按以下 4 块输出给用户：

1. **总体结论**：`✅ 通过` / `⚠️ 有条件通过（小瑕疵下一轮顺手修）` / `❌ 打回修复（存在阻断问题）`
2. **实跑验证摘要**：执行的 Maven 命令、构建耗时、通过的测试数、依赖树合规情况。
3. **发现的问题清单**（无则写“无阻断问题”，有则按 `[阻断 Blocker]` / `[重要 Major]` / `[建议 Minor]` 列出，附带 `[文件名](file:///...)` 链接与具体行号）。
4. **发给 Codex 的下一条指令**（放在代码块或引用块中，方便用户一键复制粘贴给 Codex：若打回则列出精确修复要求；若通过则包含顺手优化项 + 开启下一子任务的指令）。
