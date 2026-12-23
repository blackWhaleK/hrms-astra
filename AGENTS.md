# HRMS Astra 开发指南与编码规范（AGENTS.md）

欢迎参与 **HRMS Astra**（企业级受控 HR Agent 运行时）的研发。
本文件既是 AI 编码助手（Codex 等）的**最高行动准则**，也是人类工程师的**团队协作与代码审查标准**。在编写或修改任何代码前，请完整阅读本指南。

---

## 1. 必读上下文与唯一事实源

| 文件路径 | 作用说明 | 读写规则 |
| --- | --- | --- |
| `docs/agnes-java-spec.md` | **系统架构与业务规格说明书（v1.5 多业务系统扩展层 `astra-extend`、招聘简历扩展与按场景独立端点 MCP 服务版）** | **唯一设计事实源**。未经人类明确批准，不得偏离其中的表结构、状态机与安全红线 |
| `docs/内网模型接口协议.md`（仅本地，Git 忽略） | **智能平台大模型应用服务接入手册（V1.6，私有）** | 公司内 `xzAiGateway`（`/xzgateway/api/v1/chat`）请求头、报文格式与错误码的唯一契约依据。公开版本不附带原文，请通过公司内部渠道向项目负责人申请授权副本，禁止提交或公开转发 |
| `docs/PROGRESS.md` | **里程碑推进看板与变更记录** | 每次任务开始前必读；每完成一个可验证子任务后必须更新勾选状态 |
| `docker-compose.yml` / `.env` | 本地 openGauss 5.1（`A` 模式）、Redis `6.2.20` 与 Elasticsearch 7.17 编排配置 | M0 阶段无需启动容器即可纯内存跑通单测；联调存储、通知与检索时按需启动 |

缺少私有协议时，仍可按 `docs/agnes-java-spec.md` 第 4.2 节了解适配设计并开展常规开发和测试。修改网关契约前须取得原文核对，禁止猜测缺失字段。

**项目一句话核心心智**：
> 大模型只负责“理解意图与提议工具调用”；**Astra 内核**负责“身份识别（`rlzy_id`）、回合级版本快照锁定、行级/列级数据权限裁剪、审批组拦截、幂等调用、JCS+SHA-256 哈希链记账与故障恢复”。

---

## 2. Codex 任务推进方式（工作流协议）

请严格按**“里程碑顺序、小步切片、测试闭环”**推进，禁止一次性生成几十个未经编译验证的类。

### 2.1 单次任务标准五步法
1. **读状态**：先读 `docs/PROGRESS.md` 确认当前所处里程碑与下一个待办项，再查阅 `docs/agnes-java-spec.md` 对应章节的详细契约。
2. **定小目标**：每次只聚焦 **1 个内聚切片**（例如：“搭建父子 POM 骨架”、“实现 JCS 规范化与哈希链校验器”、“实现纯函数 Reducer 与单元测试”）。
3. **写实现**：严格遵守第 4 节《人类可读性优先编码规范》编写生产代码。
4. **跑验证**：每完成一个切片，必须执行 `mvn test`（或 `mvn -pl <module> test`）确保**编译零警告、测试 100% 通过**。测试未全绿前，禁止开启下一个切片。
5. **记进度**：在 `docs/PROGRESS.md` 中勾选已完成项，简要记录关键设计决策与验证命令结果。

### 2.2 里程碑推进顺序（严禁跳级）

- **M0：工程骨架与纯内存内核基座（零外部容器依赖，最优先）**
  1. 建立根 `pom.xml`（JDK 17 + Spring Boot `3.5.9` + Spring AI BOM `1.1.2`）及子模块目录骨架；
  2. 实现 `astra-protocol`：核心领域 Record、统一错误码枚举、RFC 8785 JCS JSON 规范化器、`SHA-256` 哈希链工具、`AES-256-GCM` 加解密工具；
  3. 实现 `astra-spi`：`AstraPlugin`、`ToolDef`、`ToolMeta`、`SkillDef`、`ModelAdapter`、`LoopFactory`、`HrmsGateway` 等核心接口；
  4. 实现 `astra-ledger`：纯函数 `Reducer`、`DecisionReducer`、`OpState` 校验器、哈希链完整性校验器、Timeline/Trace 投影器；
  5. 实现 `astra-core` + `astra-loop-default` + `astra-testkit`：`InboxManager`、`EffectRuntime`、`UncertainEffectFence`、`ToolGate`、`VerifierT0`、写工具参数粘性熔断、`AgentRevision` 回合级锁定，并用内存账本 + 脚本化假模型（`ScriptedModelAdapter`）跑通完整端到端单测。
- **M1：数据库、模型、ES7 混合检索与 HR 只读闭环**
  - 完成 `astra-store-db`（幂等无外键建表、MyBatis + XML Mapper 账本、数据库租约锁）、`astra-model-springai`、`astra-search-es7`（Spring `ElasticsearchOperations` / `ElasticsearchTemplate` 操作 ES 7.x）、`astra-hr`（4 个内置代码插件、Mock HRMS 种子数据、只读工具、工资条 L4 加密）、声明式 HTTP 工具执行器与 `RlzyIdentityFilter`。
- **M2：后台可配审批组、受控写操作与跨副本恢复**
  - 完成审批组与路由规则引擎、请假与补卡写工具、`PARKED` 挂起与 Redis Pub/Sub（`StringRedisTemplate`）跨副本唤醒、幂等查单与人工对账闭环。
- **M3：Web 工作台（Vue 3）与 K8s 生产交付**
  - 完成 `astra-web`（对话页、审批台、带分段 Prompt Diff 的 Trace 检视器、插件与提示词/工具集版本发布回滚后台）、90 天数据保留清理定时任务、Helm Chart。
- **M4：真实自研 HRMS 适配预留与压测验收**
  - 完善 `HttpHrmsGateway` 适配层骨架与集成验收测试套件。
- **M5：企业内网基础设施全面适配重构（GaussDB 505 `A` 模式 + 去外键/去 Flyway + Redis + ES Template）**
  - 将存储模块统一重命名为 `astra-store-db`，适配集中式 GaussDB 505（`A` 模式，本地采用 `enmotech/opengauss-lite:5.1.0`），移除全部物理外键与 Flyway，切换跨副本广播为 Redis `StringRedisTemplate`，并将 `astra-search-es7` 切换为 Spring Data Elasticsearch `ElasticsearchTemplate`。
- **M6：内网双配置切换、Redis `6.2.20`、无 Embedding 制度检索与双模型网关热切**
  - 将本地缓存锁定为 `redis:6.2.20-alpine` 并建立 `local` / `intranet` 双环境配置文件一键切换（含 ES Basic Auth 与 Redis 指定 `database`）；在 `astra-search-es7` 支持无外部 Embedding 接口的纯 ES 7.x 原生增强 `bm25` 检索模式（可与 `hybrid` 配置切换）；按第 1 节所列私有协议实现内网 `xzAiGateway` 适配器（含 15 个动态公共请求头与**仅限该客户端实例**的 SSL 证书校验跳过），打通 DeepSeek 与内网模型的页面一键切换与回合级模型锁定。
- **M7：受控 MCP Server 对外赋能（无状态 Streamable HTTP、后台开关、分层审计与异步审批闭环）**
  - 新增独立子模块 `astra-mcp`（引入官方 `spring-ai-starter-mcp-server-webmvc`，保持 `astra-core` 零外部框架依赖），复用 `X-Rlzy-Id` / `rlzy_id` 免登录身份解析、L4 工资条零薪资明文红线、分层记账（只读写 `mcp_call_audits`，写操作创建 `loop_id='astra.mcp'` 零外部 LLM 专属账本会话返回 `PENDING_APPROVAL` 并由内置 `astra_approval_status_get` 轮询回执）。
- **M8：多业务系统扩展层（`astra-extend` + 招聘简历扩展）、“场景”概念统一与按场景独立端点 MCP 服务（v1.5）**
  - 将原 `astra-hr` 模块重命名为多业务系统扩展层 `astra-extend`，在 `com.company.hrms.astra.hr` 同级新增 `com.company.hrms.astra.recruit` 招聘扩展包（轻量双模式 `RecruitGateway`：`mock` 纯内存确定性数据不建模拟表 + `http` 适配预留；新增 `recruit_recent_resumes` 查询上海时区近 30 天简历工具，极简可选 `keyword` 入参，`MANAGER / HRBP / ADMIN` 部门隔离与手机号脱敏）；将界面文案与预置“助手”统一升级为“xxx场景”（新增 `招聘管理场景` `recruit-talent`，存量未手工改名的旧出厂名称启动幂等平滑升级，底层 `agents / agent_id` 保持兼容）；将 MCP 服务升级为按场景独立端点 `POST /mcp/{agentId}` + 纯场景级暴露开关 `mcp_scene_exposures`（仅暴露该场景当前 `active_revision` 绑定的工具集，写会话与审计直接关联 `agent_id`）。
- **M9：工作区与通用 Agent 工具集（`workspace.files` + `workspace.common` 14 工具）、四类 `EffectKind` 与 SFS 隔离（v1.6）**
  - 内核新增 `ToolMeta.EffectKind { NONE, LOCAL, INTERACTIVE, OUTWARD }`、`DecisionSnapshot.Kind.USER_QUESTION` 本人澄清挂起续跑与 `E_QUOTA`；在 `astra-extend` 新增 `com.company.hrms.astra.workspace` 双插件共 14 个工具、POI/PDFBox 解析生成、`UserSandbox` 与 `LocalEffectLedger` 幂等落盘；配套 `/api/v1/files`、提问作答接口、无状态 MCP 对 `LOCAL / INTERACTIVE` 工具三层门控、SFS 90 天/7 天保留期清理、`astra-web` 交互卡片（`echarts/core` + 安全 `marked`）与 Helm RWX SFS 卷集成。
- **M10：Web 工作台淡蓝版焕新升级（对齐 `docs/astra-ui/` 设计稿，分 `M10-1`、`M10-2` 两切片交付）**
  - 保持 Vue 3 纯 JS + 原生 CSS 零新增依赖，将独立门户收敛为单一可折叠浅蓝侧栏（生产默认保留审批中心与实时待办角标、开发身份切换与管理后台入口）并升级 `?embed=1` 窄栏顶栏；打通首屏选场景直发、`＋` 双源附件菜单（本机上传 + 引用“我的文件”已有沙箱文件）、清爽对话流（用户气泡附件胶囊、无头像助手排版与复制/耗时脚注、存量 L4/审批/提问/制度/图表卡片全保留）以及会话内 `对话 | 轨迹` 一键切换与三泳道真实账本轨迹检视。

### 2.3 本地构建与环境命令参考
- **编译与全量单测**：`mvn clean test`
- **指定模块单测**：`mvn -pl astra-ledger test`
- **拉起本地基础设施（M1 阶段再按需执行）**：先确认 OrbStack 已运行，然后执行 `docker compose up -d`

---

## 3. 架构红线（绝对不可违反的 9 条铁律）

1. **模块单向依赖铁律**（严禁反向或循环依赖）：
   - `astra-protocol` **零 Spring 依赖**（仅允许 Jackson 与 JDK 标准库）；
   - `astra-spi` 与 `astra-ledger` 仅依赖 `astra-protocol`；
   - `astra-core` 仅依赖 `astra-protocol`、`astra-spi`、`astra-ledger`——**`astra-core` 内严禁出现任何 Spring、MyBatis、Spring AI、Redis、Elasticsearch 或具体数据库驱动类**。
2. **Spring AI 手动工具与多模型网关隔离红线**：
   - 调用 `OpenAiChatModel`（如 DeepSeek）时必须显式设置 `internalToolExecutionEnabled(false)`；**严禁**使用 `@Tool` 自动执行、`ToolCallingManager.executeToolCalls()`、`ChatMemory` 或 `QuestionAnswerAdvisor`。工具 Schema 包装类的 `call()` 方法必须直接抛 `UnsupportedOperationException` 防误调；
   - 对接公司内智能平台网关（`xzAiGateway` `/xzgateway/api/v1/chat`）时，配置开启的 SSL 证书跳过（`ssl-skip-verify=true`）**必须严格限定在该网关专属的独立 `HttpClient` 实例内**，**严禁**调用 `SSLContext.setDefault(...)` 或修改 JVM 全局系统属性污染外网 HTTPS 证书校验。
3. **Elasticsearch 7.x Spring Template 规范红线**：
   - 统一在 `astra-search-es7` 引入官方 `spring-boot-starter-data-elasticsearch`，通过 `ElasticsearchOperations`（`ElasticsearchTemplate`）调用 ES 7.x（支持 Basic Auth 认证），并在客户端构建层强制注入 `compatible-with=7` 兼容协议头；
   - **严禁**使用 Spring AI 官方 `ElasticsearchVectorStore` 或 ES 8 专属顶层 `knn` 查询语法；支持 `astra.es7.retrieval-mode=bm25 | hybrid` 可配置切换：`bm25` 模式（内网无 Embedding 接口时使用）必须彻底解耦远程向量接口依赖（严禁生成随机/全零假向量凑数），走权限前置过滤 + 多字段加权 BM25 与短语加权；`hybrid` 模式必须使用兼容 ES 7.x 的 `dense_vector` + `script_score`（`cosineSimilarity + 1.0`）+ BM25 + 应用层 RRF。
4. **严禁物理外键与 GaussDB 505（`A` 模式）兼容红线**：
   - **全库严禁使用物理外键**：任何建表或修改表 DDL 中**绝对禁止**出现 `REFERENCES`、`FOREIGN KEY` 或 `ON DELETE CASCADE`；一切父子表关联校验与级联清理必须在应用层同一数据库事务内按“先删子表、后删主表”顺序显式执行；
   - **移除 Flyway 与 PostgreSQL 专属方言**：不引入 Flyway 与 `org.postgresql:postgresql`，统一使用华为 `gaussdbjdbc` 驱动（本地对接 `openGauss 5.1` `A` 模式）；**严禁**使用 `ON CONFLICT`、`MATERIALIZED`、`SKIP LOCKED`、`PG_NOTIFY`/`LISTEN`、PG 数组列、`PGobject` 及 SQL 层 JSON 运算符（`@>`、`->`、`->>`）；
   - **`A` 模式空串与日期避坑**：严禁在 SQL 中写 `col = ''` 或 `NULLIF(col, '')`（`A` 模式下 `''` 等同 `NULL`）；纯日期列统一使用 `VARCHAR(10)`（`'YYYY-MM-DD'`）规避 `A` 模式 `DATE` 带时分秒问题；跨副本实时通知统一使用 Redis（`StringRedisTemplate` + `RedisMessageListenerContainer`）。
5. **账本唯一事实源与纯函数铁律**：
   - `Reducer.reduce(LedgerState prev, Event event)` 必须是**无副作用纯函数**，绝不读写数据库或网络，绝不原地修改 `prev` 对象；追加事件落库前必须先在内存试跑 `reduce` 做关系与版本校验。
6. **副作用三明治与防重单铁律**：
   - 外部调用前必写 `effect/intent`，返回后与结果在**同一个数据库事务**中写 `effect/settled`；写工具超时未知时必须激活 `UncertainEffectFence` 围栏，严禁自动换新幂等键重发。
7. **身份统一命名与免登录铁律**：
   - 本期不建登录页/密码表；人员唯一标识在全工程统一命名为 **`rlzyId`**（JSON/HTTP 参数与数据库列名为 `rlzy_id`，请求头为 `X-Rlzy-Id`），禁止混用 `empId`、`staffNo`、`userId` 等同义词。
8. **L4 薪酬机密零进模型铁律**：
   - 工资条明细只允许放入 `Event.uiDetails`（经 `AES-256-GCM` 加密存 `events.details_enc`，仅会话本人可调接口解密），发往大模型的 `summaryText` 严禁包含任何具体薪资金额。
9. **版本与模型档位回合级锁定边界铁律**：
   - 新回合开启（`turn/start`）时读取并锁定 Agent 当前 `active_revision` 以及本回合选定的模型提供方（`modelProvider` / `model`）；回合运行中途及 `PARKED` 审批挂起恢复期间严格使用该锁定的配置与模型快照；回到 `IDLE` 开启下一回合时平滑切换至最新 `active_revision` 及用户在页面新选定的模型档位。

---

## 4. 编码规范约束（以“便于人类阅读”为第一优先级）

AI 生成代码最容易犯的毛病是“堆砌巨型类、过度抽象、深层嵌套、命名随意”。本工程要求写出的每一行代码都像资深工程师手写一样清爽易读：

### 4.1 体量与结构约束
- **职责单一，拒绝无边界堆砌**：不设机械的单文件/单方法行数硬上限，但应保持类与方法内聚易读——避免把权限校验、状态流转、持久化与外部调用全部塞进同一个巨型类或长方法，职责明显分化时合理拆分协作类或提取具名辅助方法。
- **避免过长参数列表**：方法参数超过 **4~5 个** 时，优先封装为语义明确的 `record` 或参数对象（如 `TurnStartCommand`、`LeaveApplyRequest`）。
- **包结构按“业务特性/职责”划分**，不要把几十个无关类全塞进同一个 `util` 或 `service` 大包。统一根包名：`com.company.hrms.astra.<module>`。

### 4.2 控制流与现代 Java 17 惯用法
- **卫语句优先（Early Return）**：先处理空值、非法状态与权限拦截并提前返回/抛异常，把主干正常逻辑留在最外层缩进。**方法内缩进嵌套尽量不超过 3 层**。
- **善用 `record`、`sealed interface` 与合理使用 Lombok**：
  - 不可变事件载荷、DTO、状态快照、配置项推荐优先使用原生 `record`（可在紧凑构造器中做合法性校验）；
  - 普通业务组件、可变实体或日志/构造器样板代码**允许按需使用 Lombok**（如 `@Slf4j`、`@RequiredArgsConstructor`、`@Getter` 等，注意在对应 `pom.xml` 声明 `optional`/`provided` 编译期依赖即可）；
  - 有限状态分支（如 `StepOutcome`、`EffectOutcome`、`DecisionStatus`）优先用 `enum` 或 `sealed interface`，配合 `switch` 表达式穷举，让编译器帮人类防漏分支。
- **拒绝炫技式 Stream**：超过 3 步或包含复杂副作用/异常处理的集合操作，用语义清晰的普通 `for` 循环或提取具名私有辅助方法（如 `filterVisibleToolsForActor(...)`），禁止写一坨十几行嵌套 Lambda，也**禁止嵌套三元表达式 `a ? (b ? x : y) : z`**。

### 4.3 命名与常量规范
- **统一领域词汇表**（全局保持一致，不造近义词）：
  - 会话：`Session`（主键 `sessionKey`）
  - 回合 / 步骤：`Turn` / `Step`
  - 账本事件 / 状态：`Event` / `LedgerState` / `OpState`
  - 副作用记录：`EffectIntent` / `EffectSettled`
  - 人工审批决策：`DecisionSnapshot` / `ApprovalGroup` / `ApprovalRule`
  - 版本快照：`AgentRevision` / `SkillRevision` / `DeclarativeToolRevision`
  - 人员唯一标识：`rlzyId`
- **禁止魔法值**：事件类型名（如 `EventTypes.TURN_START = "turn/start"`）、寄存器键名、错误码、默认阈值（如 `32 * 1024` 字节、`90` 天）必须定义为具名常量。

### 4.4 注释与 Javadoc 规范（写“为什么”，不写废话）
- **使用中文编写业务与架构注释**，方便团队成员快速审阅。
- **必写注释的位置**：
  1. 每个 `public class / interface / record` 顶部必须有简明 Javadoc（说明该类型的职责边界、线程安全性、在架构中的角色）；
  2. 状态机跃迁、哈希计算、事务边界、安全拦截规则处，必须注释清楚**“为什么要这样设计 / 保护什么不变量”**（例如解释为什么 `uiDetails` 不进明文哈希而用密文摘要进哈希链）。
- **禁写废话注释**：不要写 `// 获取名称`、`// 设置ID` 这类把代码字面意思复读一遍的噪音注释；不要把废弃代码注释掉留在文件里（直接删除，历史由 Git 管理）。

### 4.5 异常处理与日志规范
- **统一业务异常**：所有预期内业务与状态机拒绝统一抛出 `AstraException(ErrorCode code, String message, Map<String, Object> detail)`（错误码严格使用规格书定义的 `E_RELATION`、`E_LEDGER_INTEGRITY`、`E_DATA_SCOPE`、`E_SEAM_MISSING` 等）。
- **严禁吞异常**：禁止空的 `catch (Exception ignored) {}`；捕获底层异常转换抛出时必须保留原始 `cause`。
- **日志安全脱敏**：日志必须携带 `sessionKey`、`rlzyId`、`traceId`（公司内网关调用可附带 `reqSeqNo` / `rspCode`）便于排查，但**严禁**在日志或异常消息中打印手机号、身份证号、银行卡号、工资条明文、数据库/Redis/ES 密码以及大模型网关 `API Key` / `AccessCode`。

### 4.6 数据库与前端代码规范
- **持久层与 SQL 规范（`astra-store-db` 等数据库访问模块）**：
  - **严禁使用数据库物理外键**：所有 DDL 脚本（`astra-schema.sql`、`mock-hrms-schema.sql`）中严禁定义 `REFERENCES` / `FOREIGN KEY` / `ON DELETE CASCADE`，级联删除逻辑一律收归应用层 MyBatis 事务显式按序执行，并为子表关联列建立普通索引；
  - 统一使用官方原生 **MyBatis**（`org.mybatis.spring.boot:mybatis-spring-boot-starter:3.0.4`），严格采用 **Java `@Mapper` 接口 + `src/main/resources/mapper/*.xml` 文件分离**模式；
  - **Java 与 SQL 彻底分离**：生产 `.java` 代码中严禁手写业务 SQL 字符串（禁止使用 `JdbcClient`、`JdbcTemplate` 编写业务 DAO，也禁止在 Mapper 接口上堆砌 `@Select/@Insert` 长 SQL 注解；仅启动期幂等执行建表 `.sql` 资源脚本除外）；JSON 与列表字段统一存为 `TEXT` 列并通过标准 `setString/getString` MyBatis `TypeHandler` 配合 Java 17 `record` 构造映射，消除业务类手写 `ResultSet` 拆包代码及对特定驱动对象（如 `PGobject`）的耦合；
  - **XML 可读性、GaussDB `A` 模式兼容与防注入红线**：Mapper XML 内 SQL 关键字统一大写、缩进工整，严禁使用 PG 高版本方言（如 `ON CONFLICT`、`SKIP LOCKED`、`MATERIALIZED`、`@>`/`->>`）及 `''` 空串等值判断；多参数 Mapper 方法必须显式标注 `@Param`；参数绑定强制使用 `#{...}` 预编译占位符，**严禁使用 `${...}` 拼接任何业务或外部输入变量**。
- **前端可读性（`astra-web`）**：采用 **Vue 3 + 极简少依赖** 路线（纯 JavaScript `<script setup>` + 原生语义化 CSS，不引入 TypeScript、Element Plus 等重型第三方 UI 组件库，最大限度降低企业内网 npm 依赖门槛）；保持单文件组件职责内聚，复杂页面合理拆分子组件或抽离 `composables/useXxx.js`。

---

## 5. 代码正反例速览（供编写与自检对照）

**反例（难读、命名混乱、嵌套深、暴露敏感数据）**：
```java
// 反例：参数过多、empId命名违规、深层if嵌套、魔法字符串
public Map<String, Object> doExec(String sid, String empId, String tName, JsonNode p, boolean flag) {
    if (sid != null) {
        if (checkPerm(empId, tName)) {
            if (!flag) {
                // ... 80 行混杂了权限、数据库写入和 HTTP 调用的逻辑
            }
        }
    }
    return Collections.singletonMap("code", "err");
}
```

**正例（结构扁平、语义自解释、强类型 Record、边界清晰）**：
```java
/**
 * 工具执行门卫：在真正发起外部调用前，依次完成角色可见性、参数 Schema、
 * HR 数据范围（DataScope）与后台审批组规则校验。
 */
public final class ToolGate {

    public ToolGateDecision evaluate(ToolInvocationContext invocation) {
        if (!isToolVisibleToActor(invocation.tool(), invocation.actor())) {
            return ToolGateDecision.rejectedBeforeEffect(ErrorCode.E_FORBIDDEN, "当前角色无权调用该工具");
        }
        if (!invocation.dataScope().allowsTarget(invocation.targetRlzyId())) {
            return ToolGateDecision.rejectedBeforeEffect(ErrorCode.E_DATA_SCOPE, "仅可操作管辖范围内的员工数据");
        }
        if (requiresHumanApproval(invocation)) {
            ApprovalRule rule = matchApprovalRuleOrThrow(invocation);
            return ToolGateDecision.awaitingApproval(rule);
        }
        return ToolGateDecision.approved();
    }
}
```

---

## 6. 测试与完成定义（Definition of Done）

一个功能只有在满足以下全部条件时才算**完成**：
1. 生产代码无任何 `TODO` 占位空实现、无硬编码假返回值、无编译警告；
2. 核心逻辑配有命名清晰的 JUnit 5 + AssertJ 测试用例（测试方法名用英文或可读下划线表达场景，如 `should_reject_append_when_hash_chain_is_tampered` 或 `@DisplayName("当历史事件被篡改时应抛出账本完整性异常")`）；
3. `mvn test` 全量通过；
4. `docs/PROGRESS.md` 已同步更新。

---

## 7. 何时应当停下来询问人类

在以下情况，**不要猜测或擅自拍板**，请停下来向人类简要说明背景并请求确认：
- **技术选型与框架评估**：在开发过程中，当发现某项能力有成熟可用的第三方框架或库时，**不要自行决定手写造轮子或直接引入框架**，必须停下来向人类简要说明“使用框架 vs 自己实现”的对比与架构影响，由人类决定是自己造轮子实现还是直接使用框架；
- 需要新增 `docs/agnes-java-spec.md` 之外的第三方重型依赖或外部中间件；
- 发现规格文档内部存在前后矛盾，影响数据库表结构或对外 REST API 契约；
- 涉及自研 HRMS 真实线上接口地址、鉴权密钥或公司内网大模型网关的真实连接参数。
