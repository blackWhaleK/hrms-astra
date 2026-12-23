# HRMS Astra 研发进度看板（PROGRESS.md）

> **说明**：本文件由开发者与 Codex 共同维护。每次开始编码前请先阅读本看板，每完成一个子任务并通过 `mvn test` 验证后，请更新勾选状态与验证记录。
> **架构规格基准**：`docs/agnes-java-spec.md`（v1.6 用户级工作区与通用工具集 `workspace`、四类 `EffectKind` 与 SFS 共享存储隔离版）
>
> **内网网关协议**：下文 M6 引用的《智能平台大模型应用服务接入手册 V1.6》为私有资料，公开版本不附带原文。核对契约时请通过公司内部渠道向项目负责人申请授权副本，仅保存在本地 `docs/内网模型接口协议.md`，禁止提交。适配设计见架构规格第 4.2 节。

---

## 当前状态概览

- **当前所处里程碑**：`M0 ~ M9` 已全部完成并留存本地 Git 基线（M9-1 `b8aa93b`、M9-2 `de027a2`、M9-3 `05f755f`）；当前进入 **`M10`：Web 工作台淡蓝版焕新升级（对齐 `docs/astra-ui/` 设计稿，分 `M10-1`、`M10-2` 两个切片交付，`M10-1` 已完成，待 Reviewer 审查提交，`M10-2` 未开始）**。
- **上线前核对**：按站点确认华为 SFS 存储类与多节点读写权限、模型连接。
- **基础设施状态**：JDK 17、Maven 3.10.2、Node 24.20.0、Helm 3.17.3。OrbStack 的 openGauss 5.1.0（A 模式）、Redis 6.2.20、Elasticsearch 7.17.24 均为 `healthy`。本轮 Java 308 项和前端 82 项全部通过。

---

## 里程碑任务拆解清单

### M0：工程骨架与纯内存内核基座（零外部容器依赖）
- [x] **M0-1**：搭建根 `pom.xml`（JDK 17、Spring Boot `3.5.9`、Spring AI BOM `1.1.2`）及各子模块目录结构
- [x] **M0-2**（`astra-protocol`）：实现 `Actor(rlzyId)`、`Event`、`OpState`、`ErrorCode`/`AstraException`、RFC 8785 JCS 规范化器、`SHA-256` 哈希链计算器、`AES-256-GCM` 加解密工具及完备单测
- [x] **M0-3**（`astra-spi`）：定义 `AstraPlugin`、`ToolDef`、`ToolMeta`、`SkillDef`、`ModelAdapter`、`LoopFactory`、`HrmsGateway`、`DataScope` 等核心契约及元数据合法性校验
- [x] **M0-4**（`astra-ledger`）：实现 `EventStore` 接口、纯函数 `Reducer`、`DecisionReducer`、`OpState` 对齐校验、哈希链篡改检测器、Timeline 与 Trace 投影器及单测
- [x] **M0-5**（`astra-core` + `astra-loop-default` + `astra-testkit`）：实现 `InboxManager`、`EffectRuntime`、`UncertainEffectFence`、`ToolGate`、`VerifierT0`、写工具参数粘性熔断、分段式 `PromptComposer`、`AgentRevision` 回合级锁定、`DefaultLoopDriver` 以及内存账本 + `ScriptedModelAdapter` 端到端闭环单测

### M1：数据库、模型、ES7 混合检索与 HR 只读闭环
- [x] **M1-1**（`astra-store-pg`）：编写 Flyway `V1__init_astra_schema.sql`，使用官方原生 MyBatis `3.0.4`（`@Mapper` 接口 + `resources/mapper/*.xml` 分离）实现账本读写、寄存器投影、内容寻址 `content_blobs` 与分布式 `writer_leases` 租约锁
- [x] **M1-2**（`astra-model-springai`）：封装 `OpenAiChatModel`（强制 `internalToolExecutionEnabled(false)`）与 `OpenAiEmbeddingModel`
- [x] **M1-3**（`astra-search-es7`）：基于 `RestClient` 实现 ES 7.x 索引初始化、分词器自动降级探测、`dense_vector` 余弦 `script_score` + BM25 + RRF 混合检索
- [x] **M1-4**（`astra-hr` + 热扩展）：按规格 §8.1 逐项交付 4 个内置 HR 代码插件及 11 个只读工具（含工资条 L4 加密隔离）、持久化 `MockHrmsGateway`、3 个预置 Agent v1、声明式只读 HTTP 工具执行器与版本化 Skill 加载器
  - [x] V2 迁移、组织与员工种子数据
  - [x] Mock HRMS 网关、假期、考勤、薪酬与幂等单据
  - [x] 四个内置插件与 11 个只读工具
  - [x] 八篇制度示例、确定性切块与 ES7 同步
  - [x] 声明式只读 HTTP 执行器与响应脱敏
  - [x] PG 版本目录与回合精确修订读取端口
  - [x] 预置 Agent v1、Skill 装载和运行时接线
  - [x] 全量 clean test 与 V1 校验和复核
- [x] **M1-5**（`astra-server`）：实现 `RlzyIdentityFilter`（`X-Rlzy-Id` / `rlzy_id` 免登录解析）、会话与只读对话 REST/SSE 接口，联调本地 PG + ES 容器跑通只读闭环
  - [x] 调整预置员工自助与经理助手的角色可见性
  - [x] Spring Boot 服务入口、ES 自动配置排除与服务专属打包配置
  - [x] 免登录身份过滤、Caffeine 缓存与 /me API 接线
  - [x] 本人会话管理、Timeline、Trace 和授权明细投影
  - [x] 有界租约调度、消息和取消、进程内 SSE 与账本游标重放
  - [x] PostgreSQL、ES7 与模拟 OpenAI HTTP 端到端验收和可执行 JAR 核验

### M2：后台可配审批组、受控写操作与跨副本恢复
- [x] **M2-1**：实现审批组、组成员与优先级路由规则管理服务及启动完整性自检
  - [x] 审批配置 Mapper、原子审计与优先级路由
  - [x] 扩展变更覆盖校验、mock 种子与启动自检
  - [x] 管理员 API 与全量验收
- [x] **M2-2**：启用 `hr_leave_apply`（请假申请）、`hr_attendance_correction_apply`（补卡申请）及其余写工具，打通 `PARKED` 挂起与审批同意/驳回后的 `approval-resume` 续跑
  - [x] 五个标准写工具、Mock 回执和 Agent 绑定层兜底
  - [x] 预置 Agent 初始化与只读 v1 平滑升级
  - [x] 审批列表、作答和租约续跑验收
- [x] **M2-3**：实现基于 PostgreSQL `LISTEN / NOTIFY` 的多副本 SSE 实时广播与唤醒机制
  - [x] PostgreSQL 独立监听连接、事务内账本与审批信号
  - [x] 跨副本唤醒、会话流与用户级审批角标
  - [x] 双副本故障恢复和全量验收
- [x] **M2-4**：实现写操作超时幂等查单（`findReceiptByIdempotencyKey`）、`UncertainEffectFence` 拦截与管理员人工对账接口，完成故障注入恢复测试
  - [x] 原键查单回执与未知对账状态机
  - [x] 管理端查询、乐观锁、事务审计与通知
  - [x] 真库故障注入与全量验收

### M3：Web 工作台（Vue 3 极简少依赖）与 K8s 生产交付
- [x] **M3-1**（`astra-web`）：搭建 Vue 3 极简少依赖工程（纯 JavaScript + 原生 CSS，零重型第三方 UI 组件库），支持独立门户与 `?rlzy_id=...&embed=1` HRMS 嵌入模式及开发态身份切换器
  - [x] 裸入口身份自举与模拟目录严格门控
  - [x] 独立门户与嵌入壳层、待办 SSE
  - [x] 单 JAR 静态托管和全量验收
- [x] **M3-2**：完成智能对话页（流式输出、Steer 插话、审批状态卡、制度引用抽屉、L4 工资条解锁卡）与审批中心页
  - [x] Timeline、审批会话定位与 SSE 关联契约
  - [x] 会话导航、消息命令与 SSE 恢复
  - [x] 对话卡片、制度引用与 L4 解锁
  - [x] 审批中心与全量验收
- [x] **M3-3**：完成 Trace 瀑布流与单步分段 System Prompt / Tools 检视及版本 Diff 视图
  - [x] 单步用量、脱敏上下文与完整性故障契约
  - [x] 本人会话导航、瀑布流与单步检视
  - [x] 分段提示词与工具 Schema Diff 及全量验收
- [x] **M3-4**：完成管理后台（Agent 编排与版本发布/回滚、插件开关、可视化声明式 HTTP 工具配置器、Skill 编辑器、审批组配置、制度上传重索引、对账与审计看板）
  - [x] Agent 草稿乐观锁、预览、不可变提示词快照、发布与回滚 API
  - [x] 插件、声明式工具与 Skill 版本管理及受控试调
  - [x] 制度维护、权限收紧与 ES7 重索引
  - [x] 用量同事务汇总、历史回填及脱敏审计查询
  - [x] Vue 管理后台与端到端全量验收
  - [x] 独立审查的四项细节修复
- [x] **M3-5**：实现 90 天数据保留期自动清理任务（`ShedLock`）、Actuator 健康检查指标与 `deploy/helm` K8s Chart
  - [x] PostgreSQL 分批清理、并发复核与 ShedLock 互斥
  - [x] 独立管理端口、探针、运行指标与排空
  - [x] 容器镜像、Helm Chart 与全量验收

### M4：真实 HRMS 适配骨架与整体验收
- [x] **M4-1**：完善 `HttpHrmsGateway`（`RestClient` + Resilience4j 超时熔断 + `rlzy_id` 与 `Idempotency-Key` 统一拦截透传）及对接自检套件
  - [x] 确定拒绝的内核结算与既有未知结果回归
  - [x] HTTP 适配、熔断隔离与对接自检
  - [x] 真实模型端到端验收与全量验证

### M5：企业内网基础设施全面适配重构（GaussDB 505 `A` 模式 + 去外键/去 Flyway + Redis + ES Template）
- [x] **M5-1**（容器环境与 `astra-store-db` 模块骨架）：更新 `docker-compose.yml` 与 `.env`（切换为 `enmotech/opengauss-lite:5.1.0` `A` 兼容模式 + `redis:7-alpine` + `elasticsearch:7.17.24`）；将 `astra-store-pg` 模块重命名为 `astra-store-db`（包名 `com.company.hrms.astra.store.db`），彻底移除 `org.postgresql:postgresql` 与 `flyway` 依赖，切换为参数化华为 `gaussdbjdbc` 驱动并引入 `spring-boot-starter-data-redis`
- [x] **M5-2**（`astra-store-db` 无外键建表与 GaussDB `A` 模式 SQL 重构）：编写零物理外键（严禁 `REFERENCES` / `FOREIGN KEY` / `ON DELETE CASCADE`）的 `astra-schema.sql` 与 `mock-hrms-schema.sql` 及 `astra.db.init-schema` 幂等初始化器；将 JSON/数组列统一改为 `TEXT` 标准字符串读写（移除 `PGobject` 与 JDBC `Array`），纯日期列改为 `VARCHAR(10)`（`'YYYY-MM-DD'`），处理 `A` 模式空串 `''` 转 `NULL`；全面重写 Mapper XML 清除 `ON CONFLICT`、`MATERIALIZED`、`SKIP LOCKED` 及 SQL 层 JSON 运算符，将保留期清理等改为同一事务内按“先删子表、后删主表”显式 `DELETE`，通过 openGauss 5.1 真库单测
- [x] **M5-3**（Redis 跨副本实时广播与唤醒）：移除原 PG `LISTEN / NOTIFY` 实现，改用 `StringRedisTemplate`（事务 `afterCommit` 发布）+ `RedisMessageListenerContainer`（含 `SmartLifecycle` 优雅停机及重连/订阅后的账本 `seq` 游标补拉与审批待办重算）驱动跨 Pod SSE 流与 `PARKED` 唤醒，通过双副本真库集成测试
- [x] **M5-4**（`astra-search-es7` 切换至 Spring `ElasticsearchTemplate`）：引入 `spring-boot-starter-data-elasticsearch`（移除启动类对 ES 自动配置的硬排除，并在客户端底层统一注入 `compatible-with=7` 协议头兼容 ES 7.x），基于 `ElasticsearchOperations` / `ElasticsearchTemplate` 重构索引初始化、分词器探测、批量写入、按条件删除及 `StringQuery`（ES 7 `script_score` `cosineSimilarity + 1.0` + BM25）双路混合召回与 RRF 融合，通过 ES 7.17 真库测试
- [x] **M5-5**（配置、Helm Chart 同步与全量回归验收）：同步更新 `application.yml`、`deploy/helm`（GaussDB + Redis 配置）及关联测试夹具，在本地 `openGauss 5.1 (A 模式) + Redis 7 + ES 7.17` 环境下完成前后端全量测试、单可执行 JAR 打包、Helm 严格校验及零外键/零 PG 方言残留核查

### M6：内网双配置切换、Redis `6.2.20`、无 Embedding 制度检索与双模型网关热切
- [x] **M6-1**（Redis `6.2.20` 升级与 `local` / `intranet` 双环境配置文件切换）：将 `docker-compose.yml` 缓存镜像切换为 `redis:6.2.20-alpine`；按规格 §17.1 建立 `application.yml`（默认激活 `${SPRING_PROFILES_ACTIVE:local}`）+ `application-local.yml`（本地 OrbStack 调试配置）+ `application-intranet.yml`（预置公司内网 GaussDB `xxx.x.x.xx:8000/hrmsdb` 用户 `dbuser`、ES `xxx.x.x.xx:9200` 用户 `elastic` Basic Auth、Redis `xxx.x.x.xx:6379` `database: 11` 及环境变量覆盖占位）；补齐 ES `username` / `password` 认证透传与 `compatible-with=7` 头共存测试、Redis `6.2.20` 指定 `database: 11` + 密码认证 Pub/Sub 测试及 `gaussdbjdbc` 带参 URL 兼容校验
- [x] **M6-2**（`astra-search-es7` 无 Embedding 原生增强 `BM25` 检索模式）：新增 `astra.es7.retrieval-mode: bm25 | hybrid`（`intranet` 与无向量网关时默认 `bm25`）；在 `bm25` 模式下彻底解耦对 `EmbeddingAdapter` / 远程 `/v1/embeddings` 的强依赖（无需假向量凑数），支持无向量字段写入制度切块、后台编辑重索引，检索采用角色 `visibility` 与 `category` 前置过滤 + 多字段加权 BM25（`doc_title^3, section_path^2, content^1`）叠加 `match_phrase` 连续短语加权；保留 `hybrid` 模式 100% 兼容原有双路 RRF，通过 ES 7.17 真库双模式测试
- [x] **M6-3**（公司内智能网关 `XzGatewayModelAdapter` 协议适配与多模型回合级路由锁定）：按私有网关协议 V1.6 与规格 §4.2 实现 `XzGatewayModelAdapter`（`POST /xzgateway/api/v1/chat`、**仅限该适配器私有 `HttpClient` 实例**的 `ssl-skip-verify` 自签证书跳过、15 个公司内公共请求头——其中 **`userId` 固定直接传当前调用员工的 `rlzyId`** + 上海时区当日唯一流水号、响应头 `rspCode` 校验与日志脱敏、剔除 `"n"` 字段与 `temperature in (0, 1.0]` 保护、流式/非流式 `stream_options` 精细控制、同时兼容 `tool_calls` 与旧版 `function_call` 及 `finish_reason=normal|safe`/`flag=1` 安全提示兜底、`tool-message-mode: openai_tool | user_envelope` 奇偶消息规整开关）；实现 `astra.llm` 多模型注册表（`deepseek` + `intranet`）与内核回合级模型锁定（**所选模型档位配置的 `model` 直接优先覆盖 `AgentRevision.primaryModel`**；运行中及 `PARKED` 续跑保持锁定模型，`IDLE` 开启下一回合平滑切换，Trace `request/header` 与 `cost/ledger` 记录档位和真实模型，`cost_daily` 按真实模型汇总），使用本地自签证书 HTTPS 模拟网关完成完备单测
  - [x] 公司内协议、档位注册与 OpenAI 本机回环兼容
  - [x] 自签 HTTPS 隔离、冷恢复与双档位真库记账
  - [x] 全量 clean test
- [x] **M6-4**（`astra-web` 页面模型切换按钮、Helm 同步与全链路回归验收）：扩展 `GET /api/v1/me` 下发已启用的模型档位列表 `modelProviders` 与 `defaultModelProvider`，扩展 `POST /api/v1/sessions/{id}/messages` 接收可选 `modelProvider`；在 Vue 3 工作台（零新增重型依赖）面向所有用户在**独立门户顶部栏**与 **`?embed=1` 嵌入模式对话头部**均提供模型切换按钮（当仅启用 `<= 1` 个模型时自动隐藏切换按钮），支持回合间丝滑切换与运行中锁定提示；同步更新 `.env`、`deploy/helm` 配置项，完成前后端全量测试、可执行单 JAR 打包与双 Profile 配置装载核验
  - [x] M6-4-0 审查遗留修复
  - [x] M6-4-1 后端接口
  - [x] M6-4-2 Vue 工作台模型切换
  - [x] M6-4-3 配置同步与全链路验收

### M7：受控 MCP Server 对外赋能（无状态 Streamable HTTP、后台工具级开关、分层审计与异步审批闭环）
- [x] **M7-1**（`astra-store-db` + 管理端 MCP 开关与审计 API）：按规格 §11.2 / §11.3 / §12.2 在 `astra-schema.sql` 幂等新增零物理外键表 `mcp_tool_exposures` 与 `mcp_call_audits`（核心表扩展至 23 张，同步更新 `DbMigrationTest`）；使用原生 MyBatis `@Mapper` + `resources/mapper/*.xml`（严格遵守 GaussDB `A` 模式红线，零 `ON CONFLICT` / 零 `''` 空串判断）实现工具暴露开关持久化与调用审计分页查询；将 `mcp_call_audits` 接入 90 天 `RetentionJob` 按批清理（永久保留 `mcp_tool_exposures`）；将“已开启 MCP 暴露的 `outward` 写工具”纳入审批兜底规则覆盖强校验（与审批配置变更共用同一数据库事务锁并写 `audit_logs`）；在 `astra-server` 提供 `GET /api/v1/admin/mcp/tools`、`PUT /api/v1/admin/mcp/tools/{toolName}/exposure`、`GET /api/v1/admin/mcp/audits` 及真库集成测试
- [x] **M7-2**（`astra-mcp` 模块骨架、无状态 Streamable HTTP 协议与只读/L4 工具闭环）：按规格 §3.2 / §4.3 / §12.3 新增子模块 `astra-mcp`（引入 `spring-ai-starter-mcp-server-webmvc`，由 `astra-server` 装配，保持内核四模块零 Spring/MCP 依赖）；扩展 `RlzyIdentityFilter` 覆盖 MCP 端点路径（默认 `/mcp`）免登录 `X-Rlzy-Id` / `rlzy_id` 解析，并通过 `McpTransportContext` 线程安全透传请求 `Identity(actor, dataScope)` 与 `traceId`；基于 `WebMvcStatelessServerTransport` + 官方 MCP SDK 实现无状态 Streamable HTTP（`initialize` / `notifications/initialized` / `ping` / `tools/list` / `tools/call`），支持按 `mcp_tool_exposures` + 插件/声明式工具启用状态 + `Actor.roles()` 实时动态裁剪 `tools/list`（后台开关与新发布声明式工具零延迟热生效），打通只读工具执行（Schema 校验、`DataScope` 拦截、`FieldMask`、`32KB` 截断、**L4 工资条零金额明文红线**）与 `mcp_call_audits` 脱敏落表，完成真实 HTTP JSON-RPC 2.0 集成测试
- [x] **M7-3**（MCP 受控写操作、`loop_id='astra.mcp'` 异步审批挂起与状态轮询闭环）：按规格 §4.3 / §12.3 / §15 打通 MCP 写工具执行链路——预检失败（未开启暴露/角色越权/`E_DATA_SCOPE`/非法参数）直接拦截并记 `mcp_call_audits(REJECTED)`（不建脏会话、不写 `effect/intent`）；预检通过后自动创建 `loop_id = 'astra.mcp'` 的专属账本会话（普通 Web 对话列表 `listOwned` 仅列 `astra.default`，本人详情/Trace 与审批中心正常可见），由零外部大模型依赖的确定性 `McpBridgeModelAdapter`（零远程 LLM 请求、零 `cost_daily` 污染）驱动进入 `ToolGate` 命中审批组 `PARKED`，立即返回结构化 `PENDING_APPROVAL`（含 `approvalId`、`sessionKey`、`approvalPath`、`expiresAt`）；复用现有审批中心同意/驳回、Redis Pub/Sub 跨副本唤醒续跑、超时原幂等键查单、`UncertainEffectFence` 与人工对账；实现内置只读 MCP 工具 `astra_approval_status_get`（强制校验 `owner_rlzy_id == actor.rlzyId` 防跨人窥探）返回最新审批状态与脱敏业务回执，完成跨副本/超时对账集成测试
- [x] **M7-4**（`astra-web` 管理后台 MCP 面板、配置/Helm 同步与全链路回归验收）：按规格 §13 / §17.1 在 `astra-web` 管理后台（Vue 3 纯 JS + 原生 CSS，零新增重型依赖）新增“MCP 对外暴露”面板，展示内置与声明式工具列表、风险/敏感度提示标签、MCP 暴露开关切换及脱敏 MCP 调用审计筛选表格；同步 `application.yml`、`.env.example`、`deploy/helm` 配置项，完成前后端全量测试、单可执行 JAR（`-Pweb`）打包、Helm 严格校验及零外键/零方言/依赖边界/密钥合规扫描

### M8：多业务系统扩展层（`astra-extend` + 招聘简历扩展）、“场景”概念统一与按场景独立端点 MCP 服务（v1.5）
- [x] **M8-1**（`astra-extend` 模块重构 + `recruit` 招聘简历扩展 + 预置“xxx场景”统一）：按规格 §3.2 / §6.1 / §8.1 / §8.3 将原 `astra-hr` 模块目录及 Maven `artifactId` 重命名为 `astra-extend`（同步父子 `pom.xml`，保持内核四模块零外部依赖）；在与 `com.company.hrms.astra.hr` 同级新建 `com.company.hrms.astra.recruit`（`model / gateway / plugin / config` 分层），支持 `astra.recruit.mode=mock | http` 轻量双模式（`MockRecruitGateway` 采用基于上海时区 `Clock` 的纯内存确定性近 30 天与超 30 天对照简历数据，**零新增数据库模拟表**；`HttpRecruitGateway` 预留 `RestClient` + Resilience4j + `allowed-hosts` SSRF 白名单 + `X-Rlzy-Id` 透传），注册 `recruit.resume` 插件与只读工具 `recruit_recent_resumes`（极简可选 `keyword` 入参、固定 `[today.minusDays(30), today]` 时间窗、`MANAGER / HRBP / ADMIN` 角色与部门级范围隔离、`FieldMask` 候选人手机号掩码）；将预置 3 个助手显示名称统一改为 `员工自助场景`、`部门经理场景`、`HRBP 专员场景`（支持存量未手工改名的旧出厂名称启动幂等平滑迁移，底层 `agents / agent_id` 保持不变），并新增预置 `recruit-talent`（`招聘管理场景`）绑定 `recruit_recent_resumes`，通过全量单测与真库回归
- [x] **M8-2**（`astra-store-db` + `astra-mcp` + `astra-server` 按场景独立端点 `POST /mcp/{agentId}` 与纯场景级开关重构）：按规格 §4.3 / §11.2 / §12.2 / §12.3 在 `astra-schema.sql` 将 MCP 暴露表收敛为零物理外键的 `mcp_scene_exposures(agent_id)`，在 `mcp_call_audits` 增加 `agent_id` 列与 `idx_mcp_audits_agent` 索引（保持 23 张核心表、零外键、GaussDB `A` 模式兼容与 90 天保留清理）；重构 `DbMcpCatalog`、`DbApprovalStore` 与 `AdminMcpController`（`GET /api/v1/admin/mcp/scenes`、`PUT /api/v1/admin/mcp/scenes/{agentId}/exposure`、`GET /api/v1/admin/mcp/audits` 支持 `agentId` 筛选，审批配置互斥锁内校验场景写工具审批兜底并记 `audit_logs`）；将 MCP 路由升级为无状态 Streamable HTTP `POST {astra.mcp.endpoint}/{agentId}`（未认证 `401`；裸 `/mcp`、多层子路径及未知 `{agentId}` 返回 `404` 不写脏审计），`tools/list` 与 `tools/call` 严格按该场景 `mcp_scene_exposures.enabled` + `agents.enabled` + 场景 `allowed_roles` + 当前 `active_revision` 绑定工具集（及底层插件/声明式工具启用状态与工具 `requiredRoles`）实时动态裁剪（L4 严守零金额明文红线）；写操作创建 `agent_id={agentId}` 且 `loop_id='astra.mcp'` 的零外部 LLM 专属账本会话（直接复用该场景审批路由规则），`astra_approval_status_get` 同时校验本人 `owner_rlzy_id` 与当前端点 `agent_id` 双重隔离，完成真实 HTTP JSON-RPC 与双副本唤醒集成测试
- [x] **M8-3**（`astra-web` 全站“场景”文案统一、管理后台场景级 MCP 面板、配置/文档同步与全链路验收）：按规格 §13 / §17.1 在 `astra-web`（Vue 3 纯 JS + 原生 CSS，零新增重型依赖）将管理后台“Agent 编排”及对话页场景选择器、审批规则、Trace 版本提示、用量统计统一呈现为“场景”（保留对话消息流中 AI 发言者角色“助手”称呼）；重构 `McpPanel.vue` 与 `McpAudits.vue` 按场景展示暴露开关、专属接入地址 `POST /mcp/{agentId}`、生效版本包含的工具与风险/L4 标签及按场景筛选调用审计；同步 `application*.yml`、`.env.example`、`deploy/helm`、`README.md`、`docs/mcp-tool-guide.md`、`docs/LEARNING_GUIDE.md`，完成前后端全量测试、单可执行 JAR（`-Pweb`）打包、Helm 严格校验与安全合规扫描

### M9：工作区与通用 Agent 工具集（`workspace.files` + `workspace.common` 共 14 工具）、四类 `EffectKind` 与华为 SFS 隔离（v1.6，分 3 轮交付）
- [x] **M9-1**（第 1 轮：内核四类 `EffectKind` / `USER_QUESTION` / `Timeline` 投影 + `astra-extend` 双插件 14 个工具与 POI/PDFBox 完整实现）：
  1. **内核与账本层**（`astra-protocol` / `astra-spi` / `astra-ledger` / `astra-core` / `RevisionTools` / `ApiErrors` 枚举分支）：新增 `ErrorCode.E_QUOTA`（同步在 `ApiErrors` 补齐 `413` 映射确保全工程编译通过）；在 `ToolMeta` 新增 `EffectKind { NONE, LOCAL, INTERACTIVE, OUTWARD }`（提供兼容构造与 Jackson 存量快照缺省 `readOnly ? NONE : OUTWARD` 反序列化）；新增 `DecisionSnapshot.Kind.USER_QUESTION`（`groupId="self:owner"`, `forbidSelfApproval=false`，不污染审批与对账）；打通 `LOCAL`（写 `effect/intent` & `settled`、免审批、免查单、异常直结 `failed` 不挂围栏、冷恢复携原 `effectId` 重入工具自幂等）与 `INTERACTIVE`（挂起 `PARKED` 与本人作答/跳过续跑）；在 `PromptComposer` 尾部 `[order=90] runtime.context` 动态附加未完成 `todo_write` 提醒；在 `TimelineProjector` 纯函数投影 `FileArtifact`、`TodoPlan`、`QuestionCard`、`UiView`（严守 `Event.uiDetails` 专用于 L4 加密红线）；
  2. **扩展层双插件与文档引擎**（父 POM + `astra-extend` 引入 `poi-ooxml:5.4.0` 与 `pdfbox:3.0.4`，保持内核四模块零外部依赖）：在 `com.company.hrms.astra.workspace` 实现 `UserSandbox`（绑定 `actor.rlzyId()`、`{root}/{rlzyId}/{uploads,outputs,.astra,.trash}`、`normalize + NOFOLLOW_LINKS/toRealPath` 防逃逸与防软链、`1GB` 配额抛 `E_QUOTA`）与 `LocalEffectLedger`（同目录 `.tmp` + `.astra/effects/{effectId}.json` + 原子 `move`）；实现 `TextDocumentCodec`、`XlsxDocumentCodec`（`ZipSecureFile` 防炸弹、多 Sheet 分页读与结构化多 Sheet/表头/列宽/冻结/公式 `.xlsx` 生成）、`DocxDocumentReader`、`PdfDocumentReader`；实现 **`WorkspaceFilesPlugin`（`workspace.files` 10 工具：`file_list / file_read / file_search[含安全正则] / file_write / file_edit / file_delete / file_move / file_copy / file_present / table_query[纯 Java BigDecimal 流式筛选分组聚合]`）** 与 **`WorkspaceCommonPlugin`（`workspace.common` 4 工具：`todo_write / calc_eval[手写 BigDecimal + java.time] / ask_user_question / ui_render[含 raw_echarts 白名单去 HTML/禁外链清洗]`）** 及完备单测
- [x] **M9-2**（第 2 轮：`astra-server` 文件与提问作答 REST、消息附件引用、MCP `LOCAL/INTERACTIVE` 门控、双 Profile 配置与 SFS 90 天/7 天清理）：
  1. [x] **文件与在线预览接口**：实现 `WorkspaceFileController`——`POST /api/v1/files`（扩展名白名单 + 文件魔数 + `20MB` 单文件 + `1GB` 配额校验 + 同名自动编号）、`GET /api/v1/files`、`GET /api/v1/files/preview`（复用后端多格式读取器在线分页预览）、`GET /api/v1/files/content`（强制 `attachment + nosniff`）、`DELETE /api/v1/files`（软删至 `.trash`）及 `MaxUploadSizeExceededException -> 413 E_QUOTA` 映射；
  2. [x] **附件引用与提问唤醒接口**：扩展 `POST /api/v1/sessions/{id}/messages` 支持 `attachments` 校验并附加结构化文件引用（不内联正文）；实现 `POST /api/v1/sessions/{id}/questions/{decisionId}/answer`（兼容卡片选项、`freeText` 自由文本回答与 `SKIP` 跳过，强制校验 `owner_rlzy_id == actor.rlzyId` 且 `kind == USER_QUESTION`，经 Redis Pub/Sub 跨副本唤醒续跑）；
  3. [x] **MCP 门控与 SFS 保留期清理**：在 `DbApprovalStore / DbMcpCatalog / AdminMcpController / McpTools` 禁止含 `LOCAL` 或 `INTERACTIVE` 工具的场景开启无状态 MCP 暴露（配置互斥锁内拒绝并记 `audit_logs`，运行时目录与执行层兜底拦截）；扩展 `RetentionJob`（`ShedLock` 互斥，与 DB 清理解耦）清理超 `90` 天用户文件、超 `7` 天 `.trash`、超 `24` 小时孤立 `.tmp` 与过期幂等标记；同步 `application*.yml` 工作区配置并完成真库/双副本集成测试
- [x] **M9-3**（第 3 轮：`astra-web` ECharts/`marked` 全套交互 UI、在线预览抽屉、Helm SFS 卷与单 JAR 全链路收官验收）：
  1. [x] **工作台与对话交互组件**：在 `astra-web` 按需引入 `echarts/core` 与轻量 `marked`（严格禁原始 HTML 标签与危险链接协议防 XSS 渲染助手 Markdown 正文）；实现输入框附件上传胶囊、单一固定可折叠 `TodoPlan` 实时进度条（原地刷新、完结收起）、`UiView` 对话流内嵌视图卡（`chart` + 白名单清洗 `raw_echarts` 支持一键下载 PNG、`metrics` KPI 网格、`table` 排序过滤表）、`FileArtifact` 交付物卡（在线预览 + 下载）、双向防死锁 `QuestionCard`（区分 `等待你确认` 状态标签，支持卡片点选及待答期底部输入框自由文本直接作答唤醒）、独立门户与 `?embed=1` 的“我的文件”及右侧多格式在线预览抽屉（`useWorkspaceFiles.js`）；
  2. [x] **管理后台、Helm 与生产合规收官**：插件面板展示 `workspace.files` 与 `workspace.common`，MCP 面板对含 `LOCAL / INTERACTIVE` 工具的场景置灰开关并展示原因提示；同步 `.env.example`、`deploy/helm`（RWX SFS PVC 挂载）与说明文档；通过前端全量单测与构建、Java 全量 `failOnWarning` 单测、`-Pweb` 单可执行 JAR 实包 HTTP 验收、`helm lint --strict` 及零外键/零禁用方言/内核零外部依赖/日志零敏感正文合规扫描

### M10：Web 工作台淡蓝版焕新升级（对齐 `docs/astra-ui/` 设计稿，Vue 3 纯 JS + 原生 CSS 零新增依赖，分 2 个切片交付）

> **生产校准 6 条防偏红线（所有切片必须严格遵守，严禁照搬静态原型的简化假逻辑）**：
> 1. **审批中心与实时角标必须默认开启展示**：静态原型默认隐藏了审批中心；生产代码中独立门户侧栏**必须默认展示“审批中心”入口及 `/api/v1/me/stream` 实时 `pendingApprovals` 待办角标**，保障 `OUTWARD` 业务写操作与外部 MCP 写请求的审批闭环。
> 2. **存量受控卡片与运行时控件零退化**：必须 100% 保留并融入淡蓝视觉——**L4 工资条按需解锁卡（`SecurePayslip`，严禁写 `localStorage/sessionStorage`）**、**业务审批状态卡与 `?session=...&decision=...` 跳链高亮**、**双向防死锁澄清提问卡（`QuestionCard`）**、**制度引用出处抽屉（`PolicyDrawer`）**、**`ui_render` 四类视图（`chart / raw_echarts / metrics / table`）**、**运行中 `STEER / FOLLOW_UP` 切换与“取消回合”按钮**及 `astra.mcp` 会话只读保护。
> 3. **“我的文件”保留完整生命周期与轻量配额提示**：升级为 `docs/astra-ui/files.jpg` 清爽卡片排版（文件类型图标 + 完整文件名换行防截断 + 在线预览/下载），**必须保留目录层级浏览（`uploads/`、`outputs/`、上一级）、上传、软删除（移入回收站）**，并将配额容量弱化为不抢眼的轻量灰字提示（避免超 `1GB` 报 `413` 时用户不知已用空间）。
> 4. **场景绑定边界清晰**：首屏（新对话态）输入框左下角自由切换目标场景；**已有会话**左下角展示当前会话锁定场景，点击切换其他场景时明确提示并引导“开启该场景新对话”（绝不误导为原地修改已有会话 `agentId`）；模型切换器保持 `modelProviders.length <= 1` 时自动隐藏，切换模型保留输入草稿。
> 5. **Trace 轨迹 100% 消费真实账本与完整性校验**：严禁硬编码假“上下文”行；三泳道、活跃耗时（扣除挂起等待）、轮次折叠、分类筛选、搜索及单步请求检视抽屉必须全部由真实 `/api/v1/sessions/{id}/trace` 与 `traceIntegrity.js / traceWaterfall.js` 驱动，保留链头 SHA-256 与 `FAULTED`（`#faultSeq`）篡改锁定警告；`?embed=1` 嵌入模式不展示轨迹入口。
> 6. **开发态身份切换与全站皮肤统一**：`switcherVisible` 为真时在侧栏底部个人区保留开发身份切换器；审批中心（`ApprovalsView`）与管理后台（`WorkbenchView`）同步应用淡蓝设计 Token，消除深黑/淡蓝新旧皮肤割裂。

- [x] **M10-1**（切片 1：M9 审查 3 项细节收敛 + 淡蓝单侧栏壳层、首屏直发、双源附件输入坞、清爽对话流与卡片化“我的文件”抽屉）：
  1. [x] **收敛 M9 审查 3 项细节**：① 精准化 `ViewValidator.java` 与 `astra-web/src/chartOptions.js` 字符串安全规则（对纯文本插值的 `metrics / table` 放开普通比较符 `< / > / =>`；对 `chart / raw_echarts` 继续严格拦截 `image: / http(s): / javascript: / data: / file: / blob: / // / url( / function(` 与 `<[a-zA-Z!/]` HTML 标签形态，放行 `"<3年"`、`">5年"` 等正常统计区间文本）；② `UiView.vue` 图表导出 PNG 改为 `Blob + URL.createObjectURL` 并临时挂载 `document.body` 点击后移除与异步释放；③ `ConversationController.withAttachments` 增加 `attachments.size() <= 20` 防御上限，`Timeline.QuestionCard` 与 `TimelineProjector` 补充投影可选已答 `response` 快照并在 `QuestionCard.vue` 非 `PENDING` 状态下回显用户已选选项或 `freeText` 摘要；
  2. [x] **淡蓝设计底座、单一可折叠主侧栏与 `?embed=1` 紧凑顶栏**：建立淡蓝 CSS 变量体系（`--bg: #edf5ff`、`--canvas: #ffffff`、`--line: #dce7f4`、`--accent: #2475e8`）与轻量内联 SVG 图标组件（零新 npm 依赖），同步统一 `ApprovalsView` 与 `WorkbenchView` 视觉风格；合并原双侧栏为单一可折叠浅蓝侧栏（品牌与收起按钮、`新对话 ⇧⌘O`、`搜索会话 ⌘K` 弹窗、`审批中心 + 实时待办角标`、`我的文件`、`工作场景` 列表、`最近会话` 分页列表、底部个人信息 + 开发身份切换 + `ADMIN` 管理后台齿轮）；升级 `?embed=1` 为紧凑单行顶栏（品牌、我的文件、搜索会话、新对话，适配 `360px / 448px / 560px`）；
  3. [x] **首屏直发、底部一体化输入坞、清爽对话流与“我的文件”升级**：实现 `welcome` 首屏（动态问候语、按所选场景切换的快捷提问胶囊、输入或带附件发送时自动先调 `POST /api/v1/sessions` 创建会话再发首条消息）；重构底部输入坞（上方单行可折叠 `TodoPlan` 进度条；圆角输入框内嵌待发附件胶囊、左下角 `＋` 菜单支持**“从本机上传”与“从我的文件选择已有沙箱文件引用”**、场景胶囊、右下角模型切换器、运行中 `STEER / FOLLOW_UP` 与取消按钮、`Enter` 发送 / `Shift+Enter` 换行兼容中文输入法 `isComposing`）；升级对话流（右对齐浅蓝用户气泡并将尾部 `{"attachments":[...]}` 解析渲染为可点击预览的附件胶囊；无头像清爽助手 Markdown 回复 + 底部一键复制按钮与本轮模型/耗时脚注；统一淡蓝卡片风格的图表、交付卡、已答回显提问卡、审批卡、制度出处与 L4 解锁卡）及卡片化“我的文件”抽屉
- [ ] **M10-2**（切片 2：会话内 `对话 | 轨迹` 一键切换、三泳道时间轴、单步模型请求检视抽屉与单 JAR 全链路收官验收）：
  1. [ ] **会话内 `对话 | 轨迹` 分段切换与真实账本三泳道轨迹视图**：在独立门户会话顶栏实现 `对话 | 轨迹` 分段切换器（与 `#/trace?session=...` 路由双向同步，`?embed=1` 隐藏）；基于真实 `/api/v1/sessions/{id}/trace`、`traceIntegrity.js` 与 `traceWaterfall.js` 重构轨迹视图——顶部“运行模式”折叠栏（展示锁定场景版本、模型、链头 SHA-256 与完整性校验结果，`FAULTED` 时锁定并提示 `#faultSeq`）、活跃总时长/轮次/模型调用统计、角色分类胶囊筛选与关键词搜索；中部**输入 / 模型 / 工具三泳道比例时间条**（点击输入点定位轮次、点击蓝色模型条滑出右侧**单步模型请求检视抽屉**展示提示词分段/工具与技能/消息/Token/与上一步 Diff 五标签、点击橙色工具条查看工具耗时与结果摘要）；下部按轮次（Turn）折叠的步骤事件列表；
  2. [ ] **全套单测、`-Pweb` 单可执行 JAR 与多宽度实机回归验收**：补齐新壳层、首屏直发、双源附件、用户气泡附件胶囊、已答提问卡回显及三泳道轨迹视图的 Node 组件单测；通过 `npm --prefix astra-web test && npm --prefix astra-web run build`、Java 全量 `failOnWarning` `clean test`、`-Pweb` 单可执行 JAR 实包验收及独立门户 / `?embed=1`（`360px / 448px / 560px`）核验，同步更新相关说明文档

---

## 变更与验证日志

| 日期 | 完成项 | 关键决策 / 备注 | 验证结果 |
| --- | --- | --- | --- |
| 2026-12-05 | 规格定稿与环境初始化 | 完成 `docs/agnes-java-spec.md` v1.1、`AGENTS.md`、`docker-compose.yml` | 待开始 M0-1 |
| 2026-12-05 | M0-1 | 父 POM 锁定 JDK 17、Spring Boot 3.5.9 与 Spring AI BOM 1.1.2，提供 JUnit 5 与 AssertJ 测试依赖。按规格建立 11 个 Java 子模块，配置内核单向依赖，并预留 `astra-web` 与 `deploy/helm` 目录 | `mvn -B -ntp test` 构建成功，父项目和 11 个子模块均为 `SUCCESS`，无构建警告。本切片为工程骨架，共运行 0 个测试，未启动容器 |
| 2026-12-05 | M0-1 工程补充 | 添加根目录 `.gitignore`，由父 POM 统一管理内部模块、JSON Schema Validator 1.5.6、Resilience4j 2.3.0 和 ShedLock 6.3.0 | `mvn -B -ntp test` 构建成功，父项目和 11 个子模块均为 `SUCCESS` |
| 2026-12-05 | M0-2 协议快照 | 实现 `Actor`、`Event`、`OpState`、事件常量与统一业务异常，覆盖 JSON 形状和可变载荷隔离 | `mvn -B -ntp test` 通过，6 个测试 |
| 2026-12-05 | M0-2 JCS 规范化 | 使用 Jackson 解析及 Java 17 实现 UTF-8 确定性规范化，覆盖 RFC 8785 数值向量、UTF-16 属性排序和非法输入 | `mvn -B -ntp test` 通过，累计 44 个测试 |
| 2026-12-05 | M0-2 哈希链 | 固定 `astra-ledger-jcs-sha256-v1` 的 ANCHOR / CHAIN 规范化载荷，将前序摘要及敏感明细密文摘要纳入链路 | `mvn -B -ntp test` 通过，累计 49 个测试 |
| 2026-12-05 | M0-2 AES-256-GCM 与全量验收 | 密文采用 12 字节随机 nonce、密文正文和 16 字节认证标签，支持关联数据认证。通用事件序列化隐藏 `uiDetails`，由授权流程显式读取 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，57 个测试全部通过，无警告、失败、错误或跳过。JCS 数值对照 V8 验证 26,134 个 binary64 样本，结果一致 |
| 2026-12-05 | M0-2 协议审查补充 | 增加 `E_UNKNOWN_EVENT`、SHA-256 摘要格式校验和等长常量时间比较，保留空诊断值并简化角色校验 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-protocol test` 通过，61 个测试 |
| 2026-12-05 | M0-3 工具契约 | 校验读写风险、重放、角色、按需披露与只读核验关系，分离模型可见 Schema 和执行入口，并为 L4 锁定模型摘要 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-spi -am test` 通过，累计 66 个测试 |
| 2026-12-05 | M0-3 插件、Skill 与提示词 | 冻结插件版本与贡献内容，校验 SemVer 和重复声明，保护四层提示词名称与顺序 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-spi -am test` 通过，累计 69 个测试 |
| 2026-12-05 | M0-3 模型与 Loop | 定义模型纯数据投影与流式正文接口，保留原始工具入参供运行时校验。Loop 通过会话绑定端口推进锁定的账本投影 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-spi -am test` 通过，累计 72 个测试 |
| 2026-12-05 | M0-3 HRMS、数据范围与全量验收 | 网关用原 `effectId` 查单，L4 工资条仅本人可查。四类范围使用可信成员快照，未知部门归属拒绝访问。SPI 生产依赖仅声明 `astra-protocol` | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，83 个测试全部通过，其中协议 61 个、SPI 22 个，无警告、失败、错误或跳过。已核对文件、方法、参数和身份命名约束 |
| 2026-12-05 | M0-3 契约审查补充 | BUNDLE_SKILLS 保留多个独立来源，L4 空结果使用固定摘要且无明细卡，工具响应和 HRMS 查单携带完整路由字段 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-spi -am test` 通过，累计 85 个测试 |
| 2026-12-05 | M0-4 事件折叠 | 纯函数校验首事件、序号、因果引用、回合与步骤闭合、工具及副作用顺序，并从不可信事件传播 taint | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-ledger -am test` 通过，账本 4 个测试 |
| 2026-12-05 | M0-4 审批与恢复 | 决策快照校验连续修订、锁定字段与单次消费，恢复挂起回合沿用锁定版本，程序计数器校验位置、taint 与顺序一致的工具批次 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-ledger -am test` 通过，账本累计 9 个测试 |
| 2026-12-05 | M0-4 事件存储与哈希链 | 添加可复用的批次预演及并发安全的内存 EventStore，密文和摘要原子提交，校验 ANCHOR、CHAIN、密文摘要及独立链头 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-ledger -am test` 通过，账本累计 15 个测试 |
| 2026-12-05 | M0-4 时间轴与审计投影 | Timeline 展示消息、工具进度和审批状态，受保护明细只投影解锁占位。Trace 保留锁定版本、提示词分段与工具哈希，验证所供内容快照并标出完整性故障 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-ledger -am test` 通过，账本累计 19 个测试 |
| 2026-12-05 | M0-4 全量验收 | 挂起步骤须随原回合重开才能继续。每个工具调用绑定一次副作用意图。追加前将事件时间截断到 PostgreSQL 可回读的微秒精度，避免持久化往返造成哈希差异 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，106 个测试全部通过，其中协议 61 个、SPI 24 个、账本 21 个，无编译警告、失败、错误或跳过。已核对依赖边界及源文件、方法和参数限制 |
| 2026-12-05 | M0-4 账本审查补充 | 加密工具结果的 Trace 保留 toolUseId 以关联耗时，审批参数预览缺失返回 E_RELATION | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-ledger -am test` 通过，账本 22 个测试 |
| 2026-12-05 | M0-5 版本与内容快照 | 增加内存版本目录、回合切换事件、批次追加与程序计数器，并提供内容寻址存储端口 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-core -am test` 通过，核心 1 个测试 |
| 2026-12-05 | M0-5 收件箱 | 将客户端命令去重与认领状态写入寄存器，按安全边界原子出队并追加用户消息 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-core -am test` 通过，核心累计 2 个测试 |
| 2026-12-05 | M0-5 副作用与围栏 | 写前记意图，恢复只用原键查单。未知结果、围栏与对账决策可同批结算，关联只读核验按业务目标清除围栏 | Maven 核心及上游验证通过，核心累计 3 个测试 |
| 2026-12-05 | M0-5 工具门卫与循环卫生 | 校验角色、JSON Schema、写参数粘性熔断、数据范围与围栏，覆盖不可信输出、截断与 T0 检测 | Maven 核心及上游测试通过，核心累计 5 个测试。Schema 库测试日志绑定警告在全量验收前处理 |
| 2026-12-05 | M0-5 提示词与调度端口 | 分段请求和内容寻址审计，按角色与阈值披露工具，运行时从账本重建已加载技能与会话消息。默认驱动按 op.state 调度 | Maven 核心、默认循环及上游测试通过，核心累计 6 个测试且日志无警告 |
| 2026-12-05 | M0-5 会话运行时接线 | 账本驱动模型、工具批次、审批挂起恢复、L4 加密、纠偏和取消，模型调用前记录请求哈希与快照 | Maven 核心、默认循环及上游测试通过，核心累计 6 个测试 |
| 2026-12-05 | M0-5 端到端闭环 | 脚本模型与故障网关覆盖 L4、越权、STEER、审批期间版本锁定、未知围栏、人工对账、崩溃后原键查单、熔断、T0、重复提醒和按需披露。压缩相位也从账本冷恢复 | Maven 测试套件及上游通过，端到端 11 个测试 |
| 2026-12-05 | M0 收官 | 共享同一内存账本的驱动按会话串行推进，输入和取消独立写入账本。模型正文增量在 T0 验收后发布。无外部容器参与 M0 验收 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，124 个测试全部通过，其中协议 61 个、SPI 24 个、账本 22 个、核心 6 个、端到端 11 个。无警告、失败、错误或跳过，已核对依赖边界及源码行数和参数限制 |
| 2026-12-05 | M0-5 审查补充 | 保留真实审批参数、申请部门及作答原因，两类人工对账结论均解除围栏。写入互斥细化至会话，T0 纠偏闭合当前步骤并遵守重试预算 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过，核心 7 个、端到端 13 个测试 |
| 2026-12-05 | M1-1 迁移与依赖 | V1 逐字对齐 §11.1 共 21 张表，保持独立普通 JAR。Maven 忽略传递依赖声明的仓库 | PG 模块及上游测试通过，迁移资源打包测试通过。容器镜像下载期间容器用例待实跑 |
| 2026-12-05 | M1-1 事务账本与内容快照 | 在会话行锁下预演和原子写入事件、寄存器、审批投影与链头，内容快照按 JCS 摘要去重。首次开启回合前用修订号 0 表示未锁定 | PostgreSQL 16.16 容器实测通过。PG 模块 6 个测试，覆盖迁移、密文与微秒回读、寄存器删除、写入失败整批回滚及内容去重 |
| 2026-12-05 | M1-1 会话写租约 | DB 时间驱动抢占和续期，释放保留代际。受保护追加事务先锁会话再锁租约，提交前复核期限 | PostgreSQL 16.16 上 PG 模块累计 8 个测试通过，验证并发抢占、并发双写、过期及旧代际拦截 |
| 2026-12-05 | M1-1 PostgreSQL 运行时联调 | 真库工资条为认证密文。审批挂起后另一租约持有者冷恢复，决策索引同步至 CONSUMED，保护原回合修订，下一回合采用新修订 | PostgreSQL 16.16 上 PG 模块累计 9 个测试通过 |
| 2026-12-05 | M1-1 全量验收 | 使用 OrbStack 的 PostgreSQL 16.16，测试通过 `ASTRA_PG_IT_URL`、`ASTRA_PG_IT_USER`、`ASTRA_PG_IT_PASSWORD` 连接并隔离到随机 schema。核对 V1 与规格逐字一致、依赖与普通 JAR 打包约束 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，136 个测试全部通过，无警告、失败、错误或跳过 |
| 2026-12-05 | 持久层架构规范调整 | 经人类负责人决策，持久层由 `JdbcClient` 模板驱动统一调整为官方原生 MyBatis `3.0.4`（`mybatis-spring-boot-starter` + `@Mapper` 接口与 `resources/mapper/*.xml` 分离），已同步更新 `AGENTS.md`、`docs/agnes-java-spec.md`、`docs/REVIEWER.md` | 待 Codex 完成 `astra-store-pg` 的 MyBatis 重构与全量真库单测回归 |
| 2026-12-05 | M1-1 依赖与真库测试基线 | 父 POM 纳管 MyBatis Starter 3.0.4，PG 测试默认连接 Compose 的 PostgreSQL，仍可通过环境变量覆盖，并用独立随机 schema 隔离 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-store-pg -am test` 成功，PG 模块 9 个测试全部运行并通过 |
| 2026-12-06 | M1-1 Mapper 与事务接线 | 7 个 Mapper 的 SQL 独立存放在 XML。使用 record 构造映射与 PostgreSQL 类型处理器，账本追加和租约共用 Spring 管理的数据库事务，锁定及复核查询强制访问数据库 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-store-pg -am clean test` 成功，PostgreSQL 16.16 上 PG 模块 9 个测试全部通过，无编译警告 |
| 2026-12-06 | M1-1 MyBatis 全量验收 | 新增提交前租约到期的整批回滚与损坏 Actor 的完整性测试，兼容历史事件中值为 NULL 的来源数组。核对 V1 校验和、普通 JAR 中的 7 个 XML 与自动配置资源、内核四模块依赖边界 | 直接执行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，138 个测试全部通过，包含 PG 模块 11 个测试，零编译警告、失败、错误或跳过 |
| 2026-12-06 | M1-2 模型适配与全量验收 | Spring AI 1.1.2 承接 Chat、Embedding 和 SSE 聚合。每次推理强制关闭内部工具执行、启用流式用量，仅披露 Astra 提供的 Schema。网关单帧携带多个工具片段时可按 Agent 切换为非流式。网关异常映射为 `E_SEAM_MISSING` 并保留 cause，缺少有效响应时使用 `E_RELATION` | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，152 个测试全部通过，包含模型模块 14 个和 PG 模块 11 个，零编译警告、失败、错误或跳过。模型用例使用本机模拟网关 |
| 2026-12-06 | M1-3 前置依赖收敛 | `EmbeddingAdapter` 提供单条及批量向量端口，Spring AI 批量按网关索引还原输入顺序，自动配置尊重已有端口实现。Chat 默认选项缺失或类型不匹配时使用受控默认值 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-model-springai -am test` 通过，模型模块 19 个测试全部通过 |
| 2026-12-06 | M1-3 ES7 混合检索 | RestClient 初始化 `astra_policy_chunks_v1` 和读写别名，按 IK、SmartCN、standard 顺序探测。批量写入使用 UTF-8，写入与查询校验向量。两路召回均先按角色及分类过滤，再各取 20 条并用 RRF `k=60` 融合取前 5 条 | 直接执行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，163 个测试全部通过，ES 模块 6 个（4 个真库用例），零编译警告、失败、错误或跳过。核对 ES 7.17.24 上的 standard 回退与测试索引、别名清理，确认检索模块类路径无 Spring AI 或 Elasticsearch 客户端 |
| 2026-12-06 | M1-4 V2 迁移与组织种子 | V2 创建 8 张 `mock_hrms_*` 表。mock 模式启动或显式调用时按事务幂等初始化 6 部门、35 员工、汇报链与 HRBP 管辖关系。V1 文件保持原样 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，165 个测试。PG 随机 schema 验证 V1 升级、迁移重跑和种子保留本地修改 |
| 2026-12-06 | M1-4 Mock HRMS 业务数据 | 目录先解析可信权限范围，再按范围检索和聚合。工资单查询固定本人，单据查单按原人员、业务类型及幂等键过滤 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，167 个测试，含 PG 真库范围过滤、考勤异常、本人薪酬与幂等查单 |
| 2026-12-06 | M1-4 内置只读插件 | 四个插件注册 11 个只读工具。档案输出角色相关脱敏结果，嵌套数组支持逐项脱敏。工资条只提供固定模型摘要，金额进入已有的加密明细通道 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，169 个测试，含薪酬跨人拒绝、摘要和序列化隔离、字段脱敏及插件注册 |
| 2026-12-06 | M1-4 制度示例与同步 | 复用 V1 制度文档表，标题栈生成章节路径，按段落或句边界切分至最多 720 字符。同步按文档串行，重试以稳定切块 ID 写入 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，171 个测试，含 PG 与 ES7 真库同步、角色过滤、重复初始化和旧版本替换 |
| 2026-12-06 | M1-4 声明式只读 HTTP 执行器 | 按原始数据源及域名白名单限制目标，禁用重定向。发布绑定时校验受控路径、模板、工具前缀与 L1 至 L3 只读元数据 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，173 个测试。回环 HTTP 用例验证分组件编码、JSON 节点替换、身份及幂等头、投影脱敏、写工具和重定向拒绝 |
| 2026-12-06 | M1-4 PG 版本库与内核端口 | 复用 V1 插件、Skill、声明式工具与 Agent 表，使用配置行锁分配修订，旧回合通过纯 Java 查询端口读取精确版本 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，174 个测试，含 PG 跨上下文读取、并发发布、历史修订、草稿隔离与回滚 |
| 2026-12-06 | M1-4 Agent v1 与运行时接线 | 三个预置 Agent 按员工、经理、HRBP/管理员入口绑定工具和 Skill。发布冻结工具策略与提示词摘要。插件开关应用于后续 Agent 发布，已发布配置按精确修订加载 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过，176 个测试，含 PG 冷加载、声明式 HTTP 和 Skill 独立升级以及真实模拟工资条的密文落账与模型摘要隔离 |
| 2026-12-06 | M1-4 全量验收 | 样本业务数据限定于预置员工。PG 冷恢复继续采用已锁定修订，下一回合采用新的生效修订。核对 V1 SHA-256 与 Git 基线一致，复核内核无 Spring/MyBatis 依赖及外围模块的单向依赖 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，176 个测试，零编译警告、失败、错误或跳过，包含 PostgreSQL 16.16 和 Elasticsearch 7.17.24 真库测试 |
| 2026-12-06 | M1-5 预置助手角色 | 员工自助助手面向四种角色，经理助手面向经理与管理员。行级权限仍按调用人身份解析 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-hr -am test` 通过，覆盖经理、HRBP 和默认管理员的 Agent 可见性 |
| 2026-12-06 | M1-5 服务骨架 | 服务入口显式排除两项 Elasticsearch 自动配置，对齐 §17.1 配置模板，只在服务 POM 启用 Spring Boot 打包插件 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过 |
| 2026-12-06 | M1-5 身份与 /me | 请求头优先，可信身份及数据范围缓存五分钟，合并配置的管理员角色，返回可用 Agent 生效修订。异常正文和日志使用固定脱敏字段 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 编译与上游回归通过，HTTP 行为随端到端切片验收 |
| 2026-12-06 | M1-5 会话与投影 | MyBatis 按所有者查询会话，读账本时复核首事件的身份和 Agent。Timeline 隐藏敏感数据，Trace 加载内容寻址快照，明细按原会话与序号认证解密 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过 |
| 2026-12-06 | M1-5 调度与 SSE | 驱动在 PG 租约下推进，饱和时通过持久化 inbox 扫描恢复唤醒。SSE 通过独立发布端口接收提交及已验收增量，按游标重放账本 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过 |
| 2026-12-06 | M1-5 全量验收 | 仅同步仍采用旧出厂角色的 v1 Agent 入口元数据，配置管理员在身份与 Mock 网关使用同一范围。真实 HTTP 验证身份优先级、会话隔离、inbox 幂等、制度/档案/工资条、SSE 游标重放、取消、本人解密和完整 Trace | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，177 个测试，零编译警告、失败、错误或跳过。服务及上游打包通过，检查 10 个 JAR，只有 `astra-server` 含 `BOOT-INF`。V1 校验和与 Git 基线一致 |
| 2026-12-06 | M2-1 审批持久层与路由 | 复用 V1 审批表和审计表。单次查询返回路由与成员快照，按匹配维度数、优先级及规则标识排序 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-store-pg -am test` 通过，PG 模块 16 个测试，零失败、错误或跳过 |
| 2026-12-06 | M2-1 覆盖校验与 mock 种子 | 区分 Agent 活跃修订与目录覆盖，共用事务锁保护跨副本并发提交。mock 为五个标准写工具预置管理员和 HRBP，启动 Runner 执行后校验覆盖 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过，含规则缺失回滚、跨副本并发变更与服务只读回归 |
| 2026-12-06 | M2-1 管理员 API 与全量验收 | 管理员可搜索、补全人员及维护审批配置，配置提交与审计同事务。失去兜底的请求返回受影响的工具及 Agent。调度在启动自检通过后开始。声明式写工具保留原幂等键，无查单适配时直接进入未知结果围栏 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，185 个测试，零编译警告、失败、错误或跳过。验证真实 HTTP 管理、无外部写工具的非 mock 空 schema 启动和缺失兜底时启动失败，V1 与 Git 基线一致 |
| 2026-12-06 | M2-2 标准写工具 | 内置工具完整注册，代码写工具在 Agent 绑定层校验兜底，声明式写工具继续双层校验。写工具使用现有幂等回执表，入职和调岗在审批前校验目的部门 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-hr -am test` 通过 |
| 2026-12-06 | M2-2 预置 Agent 升级 | Mock 先初始化规则再发布写工具，缺少覆盖或 HTTP 首次初始化时只绑定读工具。只为未修改的出厂只读 v1 幂等发布 v2，旧快照与模型、Skill 修订保留 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过 |
| 2026-12-06 | M2-2 审批续跑与全量验收 | 审批列表和角标使用当前组与账本冻结资格，作答在账本更新中校验修订、过期和禁止自批。审批摘要只投影允许字段。PARKED 释放租约，作答后唤醒并沿原修订续跑，扫描补偿丢失唤醒与过期。五种工具使用原 effectId 保存和复用业务回执 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，189 个测试，零编译警告、失败、错误或跳过。真实 HTTP 覆盖同意、驳回、并发作答、资格撤销、越权与回合版本锁定，内核用例验证过期边界 |
| 2026-12-06 | M2-3 PG 通知接线 | 通道按 Schema 隔离。账本和审批变化在同一 PG 事务登记通知，监听端使用独立连接并在重连注册后触发补拉 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-store-pg -am test` 通过，PG 模块 20 个测试 |
| 2026-12-06 | M2-3 服务接线 | 复用 PG 会话写租约与恢复扫描。会话流按序号补拉，已验收正文切片后认证加密。待办流复用 `countPending`，监听恢复后重新发送当前总数 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am test` 通过，既有服务测试全绿 |
| 2026-12-06 | M2-3 双副本验收 | 双实例共享随机隔离 Schema。推迟恢复扫描验证通知唤醒与跨实例租约接管，强制结束 B 的 PG 监听连接后验证漏收通知由账本游标与角标重算补齐。验证跨副本取消、L4 隔离、超 8 KB 多字节正文切片以及两类 SSE 的停机重连事件 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，190 个测试全部通过，无编译警告、失败、错误或跳过 |
| 2026-12-06 | M2-4 内核恢复与对账状态机 | 冷恢复读取账本原键，命中时返回单号和状态。普通审批仍不可过期复活，历史未知单只允许在围栏有效时作答一次 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过 |
| 2026-12-06 | M2-4 管理端对账 | 待办由决策状态和当前围栏共同确定，原始围栏事件提供完整 effectId。对账结论、围栏、索引、脱敏审计和通知同事务提交 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=ReconciliationIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 通过，含审计失败回滚、权限拒绝和并发作答 |
| 2026-12-06 | M2-4 真库故障注入与 M2 全量验收 | 验证写超时和副本冷接管只查原键并透传回执，未知结果拦截同参重提。验证两种管理端结论、历史过期单补对账、普通审批过期终态、权限和并发冲突、审计失败回滚及围栏解除后的 SSE 和重新申请 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 成功，193 个测试全部通过，无编译警告、失败、错误或跳过 |
| 2026-12-06 | M3-1 开发身份自举 | 匿名自举仅开放精确 GET 路径，服务端同时校验开发开关、mock 模式和模拟网关实例，只返回模拟身份标识及姓名 | `PortalEntryIntegrationTest` 通过，含关闭开关、非 mock、替换网关及静态入口覆盖 |
| 2026-12-06 | M3-1 Vue 工作台壳层 | 运行依赖仅 Vue。Vite 开发代理默认指向本机服务，可用 `ASTRA_API_TARGET` 覆盖。嵌入固定 URL 身份，门户按服务端角色裁剪 Hash 导航。身份切换清空资料和角标、关闭旧订阅，待办流支持浏览器与服务端重连 | `npm --prefix astra-web test` 通过 12 个原生单测，`npm --prefix astra-web run build` 成功。浏览器验收裸入口、身份切换、角标和嵌入隔离 |
| 2026-12-06 | M3-1 单 JAR 与全量验收 | `web` profile 只在启用时检查并复制预构建产物。核对 11 个 JAR，只有 `astra-server` 含 `BOOT-INF`，其静态首页及引用的 JS/CSS 与 `dist` 一致。缺少首页时打包明确失败 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过，194 个测试全部通过，无编译警告、失败、错误或跳过。`mvn -B -ntp -Pweb -DskipTests package` 成功，额外通过 `-Pweb` 首页集成测试 |
| 2026-12-06 | M3-2 后端投影与 SSE 契约 | Timeline 提供同一快照的链头、运行状态和版本切换记录。制度引用取自历史工具结果。审批会话定位仅对所有者返回。已验收正文片段携带助手消息序号与 UTF-16 偏移，账本序号负责重连补齐 | Maven 定向通过共 13 个投影、内核与真库 HTTP 测试，含跨副本片段恢复、版本回滚、本人审批会话定位及 L4 隔离 |
| 2026-12-06 | M3-2 会话与命令 | 门户与嵌入共用会话导航，按运行状态呈现发送方式。未知提交结果重试复用原命令编号。订阅用账本游标新建连接，快照收敛迟到或缺失的正文片段，切换时清理连接与在途请求 | 18 个 Node 原生测试、Vite 构建及 Maven 协议回归通过 |
| 2026-12-06 | M3-2 对话卡片 | 同次工具调用折叠为一张卡片，按最新决策显示审批状态。引用原文按文本显示。工资条只在显式解锁后进入卡片内存，收起、切换与页面离开时清除并中止请求 | 21 个 Node 原生测试、Vite 构建及账本模块 Maven 回归通过 |
| 2026-12-07 | M3-2 审批中心与全量验收 | 待办与已办使用脱敏投影，作答携带审批修订和意见。状态冲突与资格变化后刷新队列和角标。本人可跳至对话内审批卡，其他审批人可查看脱敏摘要 | `npm --prefix astra-web test` 通过 23 个测试，`npm --prefix astra-web run build` 成功。`mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过 195 个测试，零编译警告、失败、错误或跳过。`mvn -B -ntp -Pweb -DskipTests package` 成功，核对单个可执行 JAR 内的静态首页与 JS、CSS 和 `dist` 一致。浏览器用模拟数据验收会话操作、工资条清除、制度原文、审批角标及嵌入模式 |
| 2026-12-07 | M3-3 Trace 后端契约 | 已知网关用量以普通 cost/ledger 事件与响应同批提交，并关联精确请求序号。按压缩边界索引脱敏消息，受保护工具结果与审批入参隔离。鉴权后 Trace 的 409 仅公开已知故障序号 | 6 个投影测试、14 个内核运行测试及 4 个真实 HTTP 集成测试通过，覆盖纠偏、压缩、内容与事件篡改以及越权隔离 |
| 2026-12-07 | M3-3 瀑布流与单步检视 | 个人会话选择与对话互相链接。按回合、步骤归集推理、工具和审批，分别呈现活跃区间、审批等待和挂起恢复。完整性故障隔离全部详情 | 28 个 Node 原生测试、Vite 构建及 Maven 账本模块验证通过 |
| 2026-12-07 | M3-3 版本 Diff 与全量验收 | 默认对比上一次推理，允许任意切换基准。按名称与来源对齐提示词段，按工具名对齐 Schema。行级 LCS 矩阵超限时保留公共前后缀，按区块显示变更 | `npm --prefix astra-web test` 通过 32 个测试，`npm --prefix astra-web run build` 成功。`mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过 196 个测试，零编译警告、失败、错误或跳过。`mvn -B -ntp -Pweb -DskipTests package` 成功，核对单 JAR 中的首页与 JS、CSS 和 `dist` 一致。浏览器以模拟数据验收会话入口、双向版本 Diff、消息文本、用量、两种完整性锁定及嵌入隔离 |
| 2026-12-07 | M3-4 Agent 管理 API | 复用审批配置锁，草稿用数据库时间做乐观锁。V3 为新修订保存静态提示词及每段摘要，旧版本兼容精确绑定重建。未发布助手不出现在普通会话入口 | Maven Agent、扩展目录、HR 运行时与服务集成定向测试通过，覆盖 9 个用例，零失败或跳过 |
| 2026-12-07 | M3-4 扩展与 HTTP 试调 | 三类目录支持启停、历史和回滚。真实试调仅限配置前缀内的只读 GET，复用原执行器传输和投影，写方法只离线渲染 | Maven 声明式 HTTP、审批覆盖及管理端定向通过 8 个用例。真实回环用例确认 POST 零请求、拒绝相似前缀并阻止缺兜底发布 |
| 2026-12-07 | M3-4 制度管理 | 编辑生成新版本，原文与审计同事务提交，提交后同步 ES7。检索复核 PG 当前索引状态、版本和可见级别 | Maven 制度同步与管理 API 定向通过，真库验证创建、更新、过期命中拦截和手动重索引。既有服务集成测试通过 |
| 2026-12-07 | M3-4 用量与审计 | 按上海业务日同事务更新 cost_daily。Flyway 串行回填存量，历史与增量共用账本投影视图，审批恢复不增加回合数。切换前排空旧写入者 | Maven Flyway、账本及管理 API 定向通过。服务会话集成验证 1 回合、64 输入 Token、14 输出 Token 的管理读模型 |
| 2026-12-07 | M3-4 Vue 管理后台与全量验收 | 管理页在独立门户按 ADMIN 权限加载。浏览器和真实隔离后端联合验收 Agent 预览、草稿、发布、Diff、回滚，HTTP 草稿离线试调与缺兜底提示，审批配置、制度库、审计、用量、对账入口及两种深链隔离 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过 199 项，零编译警告、失败、错误或跳过。`npm --prefix astra-web test` 通过 37 项，Vite 构建通过。`mvn -B -ntp -Pweb -DskipTests package` 通过，11 个 JAR 中仅服务 JAR 可执行，5 个 Web 产物与 dist 逐字节一致。V1/V2 与基线一致，npm 依赖无变化 |
| 2026-12-07 | M3-4 独立审查修复 | 替换 Jackson 过时 API，显式绑定 MyBatis 目录类型，验收三项 ADMIN 列表。管理页说明模型参数生效范围，预览分段使用复合键 | 后端全量 `clean test` 通过 199 项，零编译警告、失败、错误或跳过。前端 37 项测试和 Vite 构建通过 |
| 2026-12-07 | M3-5 保留期清理 | 每天上海时间 02:15 使用 ShedLock 数据库时间互斥。MyBatis 按批锁定会话并复核活跃状态、租约、待续跑审批、收件箱及对账围栏。已提交的会话级联清理之后回收无引用快照，删除时复核最近使用时间。配置、版本资产及脱敏汇总永久保留 | Maven 定向通过 `PgRetentionCleanupTest` 和 `RetentionJobIntegrationTest` 共 3 项。PG 真库覆盖级联、快照的两类引用、并发占用与刷新、严格时间阈值、幂等重跑及锁竞争 |
| 2026-12-07 | M3-5 探针、监控与排空 | Actuator 独立端口只读暴露健康与指标，健康响应只显示状态。存活仅绑定进程状态，就绪同时校验接流状态与 PG。运行时指标只含聚合值。停机排空本线程已推进的步骤并释放租约，两类 SSE 发送重连通知 | Maven 定向通过 `OperationsIntegrationTest`、`RetentionJobIntegrationTest` 与 `ServerIntegrationTest` 共 6 项，验证管理端口隔离、PG 池关闭与摘流、指标和双副本 SSE 重连 |
| 2026-12-07 | M3-5 容器与 Helm 全量验收 | Temurin 17 JRE 镜像以 UID 10001 运行。Chart 默认 2 副本、HPA 2–6、PDB 1，通过 Downward API 注入 Pod 名称，SSE 入口关闭缓冲且读写超时 3600 秒。仅业务端口经 Ingress 路由，受信监控经 NetworkPolicy 直连管理端口 | 后端全量 `clean test` 通过 203 项，零编译警告、失败、错误或跳过，含有执行中步骤的双副本排空。前端 37 项测试与 Vite 构建通过。`-Pweb` 打包后仅服务 JAR 可执行，5 个 Web 文件与 dist 逐字节一致。`helm lint --strict` 和 3 组 `helm template` 通过，kubeconform 严格校验 Kubernetes 1.33 的 16 个资源。本机 arm64 容器以模拟 HRMS、隔离 PG/ES 和模型夹具验证只读根文件系统、双端口探针、指标、Vue 首页及 SIGTERM 停机。V1/V2/V3 与 Git 基线一致 |
| 2026-12-07 | M4-1 确定拒绝结算 | 标准写工具收到已确认未执行的拒绝后，将 `effect/settled(failed)` 和脱敏工具结果同批提交。其他异常与冷恢复沿原键查单，未确认时继续保留围栏 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过，覆盖拒绝无需查单、无未知围栏及既有端到端回归 |
| 2026-12-07 | M4-1 HTTP 适配与自检 | HTTP 模式自动装配可信来源与可配置路由。身份、下属及 HRBP 范围统一走 SPI。Apache HttpClient 5 显式关闭重试和重定向，Resilience4j 隔离读、写及查单。确定未落单须有明确 `effect=none` 及约定业务码 | Maven 定向通过 `HttpHrmsIntegrationTest`、`EffectRuntimeTest` 和 `PortalEntryIntegrationTest`，覆盖四角色权限、身份及幂等键、响应体超时、熔断恢复、原键查单和结果未决围栏 |
| 2026-12-07 | M4-1 真实模型验收 | DeepSeek 官方 `deepseek-flash` 非思考模式，Embedding 使用本机夹具。外发范围限经授权的合成制度、虚构档案及申请，无完整敏感字段或薪资金额 | `DeepSeekAcceptance` 通过，真实 PG 与 ES7 验证制度引用、员工与经理行列权限、L4 固定摘要及本人解密、PARKED 审批与锁定修订续跑、Trace 快照。`cost/ledger` 与 `cost_daily` 一致，输入 26,654 Token，输出 2,210 Token。运行时精确密钥扫描通过 |
| 2026-12-07 | M4-1 全量验收 | 交付经确认的内部 REST 契约及自检套件，真实业务端点待对接方提供。Helm 从可选 Secret 注入服务令牌，真实模型用例显式门控 | 无真实凭证时 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过 206 项，零编译警告、失败、错误及跳过。前端 37 项测试与 Vite 构建通过。`-Pweb` 生成单个可执行 JAR，5 个静态文件逐字节匹配。HTTP 模式 Helm 渲染的 6 项资源通过 Kubernetes 1.33 严格校验。`git grep`、工作区、验收日志和 11 个 JAR 的密钥扫描均通过 |
| 2026-12-13 | M5 架构规格升级（v1.2） | 经企业内网实机调研与人类负责人拍板，升级 `docs/agnes-java-spec.md` 至 v1.2 并更新 `AGENTS.md`、`docs/REVIEWER.md`：1. 关系库适配集中式 GaussDB 505（`A` 模式，本地采用 `enmotech/opengauss-lite:5.1.0` + `gaussdbjdbc`），存储模块更名为 `astra-store-db`，移除 Flyway，**全库强制禁止物理外键**，清除全部 PG 高版本方言与 `A` 模式空串/日期隐患；2. 跨副本通知切换为内网标配 Redis（`StringRedisTemplate`）；3. `astra-search-es7` 切换为官方 `spring-boot-starter-data-elasticsearch`（`ElasticsearchTemplate` + `compatible-with=7`） | 架构规范文档已就绪，待 Codex 按 `M5-1 ~ M5-5` 依次推进重构并完成真库验收 |
| 2026-12-13 | M5-1 模块骨架 | 已移除旧 PG 容器，保留独立旧卷。按负责人确认使用 `com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058`，可通过 `-Dgaussdb.jdbc.groupId=com.huawei.gaussdb -Dgaussdb.jdbc.version=505.2.1.SPC0800` 覆盖。移除旧驱动强类型引用、版本迁移依赖与专用监听连接 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 133 项通过，12 个项目 `test-compile` 成功 |
| 2026-12-13 | M5-1 | openGauss 5.1.0 arm64 镜像按官方摘要校验。容器内初始化业务库，旧数据卷保留。 | Compose 三服务 healthy。内核、模型、ES 和 testkit 共 158 项通过。DbMigrationTest 定向真库通过，检查非超管、A 模式及 currentSchema |
| 2026-12-13 | M5-2 基线 | 按 §11 导出核心 21 表及 Mock 8 表，支持开关 | DbMigrationTest 三项真库通过，检查核心表、索引与全库无外键 |
| 2026-12-13 | M5-2 账本 | JSON 文本与标量寄存器、会话行锁、用量增量和内容寻址 | DbEventStoreTest、DbContentBlobStoreTest 共 5 项通过 |
| 2026-12-13 | M5-2 租约 | 会话行锁串行分配代际，写入前后重新锁定并检查有效期 | DbWriterLeasesTest、DbSessionRuntimeTest 共 4 项通过 |
| 2026-12-13 | M5-2 配置与 Mock | 审批配置锁、目录快照、按作用域查询普通标量并在 Java 组装响应 | 审批、扩展、种子与 HR 定向 14 项通过 |
| 2026-12-13 | M5-2 保留期 | 锁定后复核、按规定顺序显式删除，锁冲突回滚本批 | DbRetentionCleanupTest 三项通过，含主动使最后一条 DELETE 失败并检查五张子表全部回滚 |
| 2026-12-13 | M5-2 存储与 HR 联调 | 审批冻结资格和对账围栏由 Java 解析 | mvn -pl astra-hr -am clean test 共 161 项通过 |
| 2026-12-13 | M5-2 | ShedLock 使用 StorageBasedLockProvider 接入 MyBatis 数据库时钟。新增初始化关闭、并发用量、删除回滚及审批组级联测试。 | mvn -pl astra-store-db -am test 共 146 项通过（存储 27）。审批、管理、锁竞争定向通过。提前试跑的跨副本只读 SSE 需 M5-3 恢复广播后复验。 |
| 2026-12-13 | M5-3 | 事务提交后通过 Redis 发布最小信号，订阅恢复后按游标补拉、重算角标并唤醒审批，按生命周期顺序停机 | Maven 定向运行 DbNotificationsTest、ServerIntegrationTest、ReconciliationIntegrationTest 共 7 项全通过，含双副本、断开真实订阅连接及回滚 |
| 2026-12-13 | M5-4 | Boot 自动配置 Spring ElasticsearchTemplate，发送前统一 ES7 协议头，保留 NDJSON 和写别名约束。StringQuery 双路召回并在应用层按 RRF(k=60) 融合 | ES 7.17.24 真库验证协议、映射、分词、增删、权限和混合检索。Maven 定向运行 Es7*Test、PolicySynchronizationTest、HrExtensionRuntimeTest、服务只读闭环，共 13 项通过 |
| 2026-12-13 | M5-5 配置和定向验证 | Chart 默认由 DBA 预建表，Redis 通道按命名空间和发布名隔离。修正非流式请求专用字段、审批嵌套映射的逐行分页。 | Helm 3.17.3 严格校验及两套参数渲染通过。前端 37 项通过且构建成功。模型 19 项、空队列与审批/双副本/对账 5 项定向回归通过 |
| 2026-12-13 | M5-5 | openGauss 5.1.0 A 模式（普通账号 astra）+ Redis 7.4.12 + ES 7.17.24 通过本地验收。402 个代码与配置文件扫描无禁用依赖、外键与旧方言。内核四模块依赖方向验证通过。生产私服 505 及真实模型网关未连接 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 215 项全过，零跳过、零警告。`npm --prefix astra-web test` 37 项全过，`npm --prefix astra-web run build` 和 `helm lint --strict deploy/helm` 通过。`mvn -B -ntp -Pweb -DskipTests package` 仅生成一个可执行服务，核对全部静态文件、两份 DDL 和 16 份 Mapper，隔离启动实测 readiness UP、首页及身份接口通过，29 表、0 外键 |
| 2026-12-14 | M6 架构规格升级（v1.3） | 经负责人确认内网实机中间件参数与《智能平台大模型应用服务接入手册 V1.6》（私有协议），升级 `docs/agnes-java-spec.md` 至 v1.3 并同步 `AGENTS.md`、`docs/REVIEWER.md`：1. 缓存统一对齐 Redis `6.2.20`，建立 `local` / `intranet` 双 Profile 配置文件一键切换（含 ES Basic Auth 与 Redis `database: 11`）；2. 针对内网暂无 Embedding 接口，新增 `astra.es7.retrieval-mode=bm25 \| hybrid` 双模式，默认以“大模型检索词改写 + ES7 权限前置过滤 + 多字段加权 BM25 与短语加权”实现零外部向量接口依赖的制度检索；3. 设计 `XzGatewayModelAdapter`（`/xzgateway/api/v1/chat` + 15 项公司内公共头 + 独立客户端级 SSL 证书跳过）与 DeepSeek 双模型共管，支持 Web 页面一键切换与回合级锁定 | 文档修订就绪，待 Codex 从 `M6-1` 开始按切片推进并经 Reviewer 逐轮验收提交 |
| 2026-12-14 | M6-1 双环境与连接配置 | 依 §17.1 分离 local / intranet，公共层保留生产配置与原有 Spring AI 映射。检索模式、模型档位仅作配置预置。ES 认证复用 Boot，未新增依赖。 | Maven 定向运行 ApplicationProfilesTest 和 ElasticsearchAuthenticationTest，4 项通过。回环 HTTP 核验 Basic Auth 与 ES7 JSON、批量 NDJSON 头共存。gaussdbjdbc 506.0.0.b058 离线 acceptsURL 为 true，parseURL 保留全部 4 个参数；仅 characterEncoding 属于这 4 项中的原生属性，useSSL 未转换为 ssl 或 sslmode。可通过 DB_URL 覆盖完整连接串。未连接内网。 |
| 2026-12-14 | M6-1 Redis 真库联调 | Compose 更新为 `redis:6.2.20-alpine`，保留 Redis 7 旧匿名卷。使用同一 Compose 服务在本机回环临时启动随机密码实例，测试进程共享 REDIS_PASSWORD、REDIS_PORT 和 REDIS_DB=11，结束后自动清理。 | 匿名 PING 收到 NOAUTH，认证后库 11 返回 PONG。DbNotificationsTest 与 ServerIntegrationTest 共 5 项通过，CLIENT LIST 确认两个副本的普通和订阅连接均选库 11，验证提交后发布、回滚抑制、审批唤醒、跨副本 SSE 和断线重连。 |
| 2026-12-14 | M6-1 全量验收 | 本地 openGauss 5.1.0（A 模式）使用与内网参考 URL 相同的四个查询参数，默认免密 Redis 6.2.20 与 ES 7.17.24 均通过真库回归，Compose 三服务均 healthy。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 通过 219 项（2 分 44 秒），编译警告、失败、错误、跳过均为 0。`npm --prefix astra-web run build` 和 `mvn -B -ntp -Pweb -DskipTests package` 成功，11 个 JAR 中仅 astra-server 为 Boot 可执行包，3 份 YAML 和 5 个 Web 产物逐字节核对一致。 |
| 2026-12-14 | M6-1 内网配置切换复验 | 设置 `SPRING_PROFILES_ACTIVE=intranet`，将数据库、ES、带密码 Redis 及模型请求全部定向到本机测试环境。 | ServerIntegrationTest 4 项全部通过，6 次启动均确认激活 intranet，含 11 号库双副本通知与恢复。该复验不重复计入全量测试数。 |
| 2026-12-14 | M6-2 ES7 检索与写入 | 两种模式共享角色、分类过滤和返回侧复核。多字段 BM25 叠加标题、章节、正文短语权重 6/4/2，纯文本按分数降序、切块 ID 升序取 5 条。混合模式保留余弦脚本、双路各 20 条及 RRF(k=60)。保留 dense_vector 映射，纯文本写入省略该字段。 | Maven 定向运行 Es7PolicySearchTest 和 Es7RankingTest 共 10 项通过，覆盖 ES7 真库 _source、连续短语优先、同分排序、角色和分类前置过滤、旧切块替换、同索引分批重索引及恢复纯文本写入。 |
| 2026-12-14 | M6-2 HR 装配 | 强类型 Es7RetrievalMode 默认 BM25，只有 hybrid 才通过 ObjectProvider 解析向量端口。纯数据库测试隔离默认索引。 | Maven 定向运行 PolicySearchConfigurationTest、PolicySynchronizationTest、HrExtensionRuntimeTest 共 8 项通过，覆盖非法模式与 hybrid 缺少适配器的启动拒绝、BM25 不初始化延迟向量端口、原有混合检索和 HR 回归。 |
| 2026-12-14 | M6-2 服务集成 | BM25 下在 Boot 导入阶段排除 OpenAiEmbeddingAutoConfiguration，聊天配置保持原样。默认 HTTP 夹具不提供向量端点，混合检索及 DeepSeekAcceptance 单独启用 hybrid 与本机向量夹具。 | ServerIntegrationTest 与 AdminCatalogIntegrationTest 共 7 项通过。无向量 Bean 时验证 8 篇制度自动索引、管理端新建/更新/重索引、hr_policy_search 问答与 Timeline 引用。显式 hybrid 验证初始化和查询实际调用向量端口。 |
| 2026-12-14 | M6-2 全量验收 | local / intranet 默认 bm25。配置可用向量服务并将 ASTRA_ES7_RETRIEVAL_MODE 切为 hybrid 后需重启并在后台重索引，向量维度须与现有映射一致。重索引前无向量的旧切块仍可通过关键词召回。未调用真实模型或公司内网。 | openGauss 5.1.0、Redis 6.2.20、ES 7.17.24 均 healthy。`mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 耗时 4 分 09 秒，Maven 与 Surefire XML 均为 227 项通过（较基线新增 8 项，ES 11、HR 15、服务 18），零编译警告、失败、错误和跳过。额外覆盖返回侧越权拒绝与无效向量替换不清理旧切块。DeepSeekAcceptance 仅编译，真实模型验收未启用。 |
| 2026-12-14 | M6-3 协议与档位注册 | 通过纯 Java 目录查询启用档位，OpenAI 继续关闭框架工具执行。公司内客户端独立配置 TLS，按调用身份生成公共头，兼容同步、SSE、旧版函数与两种工具消息模式。既有服务测试将 Spring AI 夹具显式绑定到 deepseek 档位。 | Maven 定向运行 XzGatewayModelAdapterTest、RoutingModelAdapterTest、ServerIntegrationTest 只读闭环及 ConversationRuntimeTest、DisclosureRuntimeTest 共 22 项通过，包含回环工具分片、安全拦截、异常流、档位拒绝和原有压缩恢复。 |
| 2026-12-14 | M6-3 自签 HTTPS 与真库回合锁定 | 仅在 NEXT_TURN 选档，锁定 modelProvider、model、streamingEnabled，审批和压缩沿用账本。按负责人确认对齐规格 §4.2，保留 §11.2 的 DDL，DailyUsage 仅在旧事件没有 model 时查 Agent 修订。 | XzGatewayHttpsTest 与 ModelRoutingIntegrationTest 共 3 项通过。自签且主机名不匹配的 HTTPS、15 个头、12 次并发流水、错误脱敏通过。openGauss 中 PARKED 后排入 intranet 追问，重启并更改默认档位和 deepseek 配置，续跑仍使用原模型。Trace 完整性 VERIFIED，日报 openai-model 1 回合 22/8 Token，xz-model 1 回合 17/6 Token。 |
| 2026-12-15 | M6-3 全量验收 | 增加压缩期间更换目录、STEER 不改档、程序计数器及请求和用量快照错位拒绝测试。未增加依赖，未变更 DDL、Vue、Helm、.env 或 /me 和 /messages 接口。仅使用本机模型夹具，DeepSeekAcceptance 仅编译。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 耗时 3 分 51 秒，12 个项目成功。Maven 与 61 份 Surefire XML 均为 248 项通过，较 7155de5 增加 21 项（模型 +16、服务 +3、账本 +1、testkit +1）。编译警告、失败、错误、跳过均为 0。额外使用 `-DargLine=-Duser.timezone=UTC -Dtest=XzGatewayHttpsTest` 复验 2 项通过，确认 JVM 为 UTC，公共头仍按上海时间生成。 |
| 2026-12-15 | M6-4-0 审查修复 | 显式注入可选目录。NEXT_TURN 先选档再写消息，失效时记录 requestedModelProvider 和 modelFallback。默认档位也失效时以 pending=false、rejected=true 结束命令，继续认领，不污染模型上下文。Reducer、Trace、Timeline 同步。补安全拦截注释，网关行为待公司内确认。 | Maven 开启 failOnWarning 定向运行 ReducerTest、InboxManagerTest、ConversationRuntimeTest、DisclosureRuntimeTest、RoutingModelAdapterTest、XzGatewayModelAdapterTest、ModelRoutingIntegrationTest 共 33 项通过，零跳过。覆盖挂起冷恢复后回退、连续拒绝后正常出队和真库审批。 |
| 2026-12-15 | M6-4-1 后端接口 | /me 按 providerId 稳定排序，白名单仅含 providerId、label、model。无目录返回空列表与 null。消息档位随命令入队，非法选档以 E_RELATION 返回 400，网关故障仍为 503。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=ModelRoutingIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 2 项通过，零跳过。覆盖 HTTP 脱敏、无目录、默认选档、禁用与未知档位不改变链头、PARKED 追问与重复命令、重启后审批续跑及下一回合记账。 |
| 2026-12-15 | M6-4-2 Vue 工作台 | 门户工具栏与嵌入会话头共享原生按钮组，随身份重置内存选择，只有 PROMPT / FOLLOW_UP 携带档位，重试保留原命令。显示锁定、回退与拒绝提示，Trace 展示实际档位和模型。 | `npm --prefix astra-web test` 42 项通过（新增 5 项），`npm --prefix astra-web run build` 成功。Maven 开启 failOnWarning 定向运行 ConversationRuntimeTest、DisclosureRuntimeTest 共 9 项通过，零跳过。 |
| 2026-12-15 | M6-4-3 配置同步 | 同步本地 `.env` 和受版本控制的 `.env.example`，模型凭据留空。两个 Profile 均支持 DeepSeek 流式和温度覆盖。Helm 默认只启用 DeepSeek，默认校验证书，凭据仅取 existingSecret 的可选键。 | Helm 3.17.3 `helm lint --strict deploy/helm` 通过。`helm template astra deploy/helm` 分别渲染默认、双档和纯内网，逐组解析 62 个唯一环境变量及 Secret 引用。未知默认、停用默认、明文 apiKey 与 accessCode 四组负例均被拒绝。 |
| 2026-12-15 | M6-4-3 全量回归与打包 | 基线 bb5ca8e 新增 6 项 Java 测试、5 项 Node 测试。未改 DDL 或依赖。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 耗时 4 分 51 秒，12 个项目成功。Maven 与 61 份 Surefire XML 均为 254 项通过，失败、错误、跳过、编译警告均为 0，含存储 31、ES 11、服务 23 项。`npm --prefix astra-web test && npm --prefix astra-web run build` 42 项全过并构建成功。`mvn -B -ntp -Pweb -DskipTests package` 成功，11 个模块 JAR 仅 astra-server 有 Main-Class，5 个静态文件与 dist、3 个 YAML 与源码逐字节一致。 |
| 2026-12-15 | M6-4-3 双环境启动与密钥扫描 | `SPRING_PROFILES_ACTIVE=local` 与 `SPRING_PROFILES_ACTIVE=intranet` 分别启动打包 JAR。数据库、Redis、ES 和模型均定向本机，独立 schema、频道与索引。首次提前建会话收到 403，改为等待 readiness UP，并补齐本机夹具的分块请求读取后重跑。 | 两组首页、`GET /api/v1/me` 白名单与双档顺序均通过。各发两回合并核对夹具及 Trace，local 从 deepseek 切到 intranet，intranet 从 intranet 切到 deepseek，均为 VERIFIED。临时 schema 和索引已清理。`git grep`、未跟踪文件、JAR（含嵌套库）与验收日志扫描未发现真实模型密钥，随机注入的测试凭据未出现在响应和日志。未连接真实内网或外部模型，DeepSeekAcceptance 仅编译。 |
| 2026-12-16 | M7 架构规格升级（v1.4） | 经负责人访谈拍板，升级 `docs/agnes-java-spec.md` 至 v1.4 并同步 `AGENTS.md`、`docs/REVIEWER.md`、`docs/PROGRESS.md`：1. 新增独立子模块 `astra-mcp`，引入 Spring AI 官方 `spring-ai-starter-mcp-server-webmvc` 提供无状态 Streamable HTTP `POST /mcp`，复用 `X-Rlzy-Id` / `rlzy_id` 免登录机制；2. 管理后台按工具粒度提供“允许 MCP 暴露”开关（默认关闭，覆盖内置与声明式 HTTP 工具，写工具开启纳入审批兜底规则覆盖强校验，L4 工资条严守零金额明文红线）；3. 采用分层记账（只读写 `mcp_call_audits`，写操作创建 `loop_id='astra.mcp'` 零外部 LLM 专属账本会话返回 `PENDING_APPROVAL` 并由内置 `astra_approval_status_get` 轮询回执）；4. 配套 `astra-web` 管理后台开关与审计页面 | 文档修订就绪，待 Codex 从 `M7-1` 开始按切片推进并逐轮验收 |
| 2026-12-16 | M7-1 | 按 §11.2 扩展至 23 张核心表。审批配置锁内检查 astra.mcp 路由与工具启用状态，开关和管理审计原子提交。按数据库时间独立分批清理调用审计，配置永久保留。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=DbMigrationTest,DbRetentionCleanupTest,DbApprovalCoverageTest,McpAdminIntegrationTest,RetentionJobIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 13 项全过，零跳过。真库覆盖零外键、保留期、启停双向约束、ADMIN 权限和审计查询。 |
| 2026-12-16 | M7-2 | astra-mcp 独立引入官方 starter。SDK 无状态传输按请求注入不可变身份，动态复核版本、角色、范围，复用脱敏和 UTF-8 输出守卫。仅写调用审计。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=McpIntegrationTest,McpAdminIntegrationTest,ToolGateTest -Dsurefire.failIfNoSpecifiedTests=false test` 6 项全过，零跳过，覆盖真实 JSON-RPC、路径切换与禁用、热发布、L4 和只读零会话。 |
| 2026-12-16 | M7-3 | 首事件冻结单工具快照，创建事务直接推进至 PARKED 并关联审计，审批后由原调度器持租约恢复。本地桥无远程模型与日报，Web 会话只读，申请人按审批号或会话号查脱敏回执。跨会话复核本人未知围栏。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=McpWriteIntegrationTest,DbEventStoreTest,DbSessionRuntimeTest,ToolGateTest,ReconciliationIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 13 项全过，零跳过。覆盖预检、审计失败整体回滚、双副本 Redis 唤醒、旧修订执行、原键查单、对账、拒绝、过期和越权轮询。 |
| 2026-12-16 | M7-4 | Vue 3 管理面板展示来源、修订、角色、L4 和写入风险，按显式布尔值更新开关，审计按人员、工具、调用结果分页并关联审批与会话状态。MCP 会话只读。同步 application.yml、.env.example 与 Helm，端点默认开启，业务工具逐项默认关闭。 | `npm --prefix astra-web test && npm --prefix astra-web run build` 47 项全过（新增 5 项），构建成功。另用 Vue 内存渲染器挂载面板，验证风险提示、禁用与开启开关、本人审批跳链。`helm lint --strict deploy/helm` 通过，模板验证自定义路径、关闭端点及拒绝 /api/ 下路径。 |
| 2026-12-16 | M7-4 全量回归与制品 | 在本机 openGauss 5.1.0 A 模式隔离 schema、Redis 6.2.20、ES 7.17.24 下实跑，HRMS 与模型使用本地夹具，未访问真实内网网关或外部模型。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 4 分 27 秒，13 个项目成功。Maven 与 64 份 Surefire 报告一致，261 项通过（新增 7 项），失败、错误、跳过、编译警告均为 0。PolicySearchConfigurationTest 的两条启动 WARN 来自预期的错误配置用例。`mvn -B -ntp -Pweb -DskipTests package` 成功，12 个模块 JAR 中仅 astra-server 含 Main-Class 和 BOOT-INF，内含 astra-mcp 普通 JAR。5 份静态资源和 3 份 YAML 与构建输入逐字节一致。 |
| 2026-12-16 | M7-4 依赖与数据核查 | `mvn -B -ntp -pl astra-protocol,astra-spi,astra-ledger,astra-core -am dependency:tree -Dscope=compile` 确认内核无 Spring、MCP SDK 和存储框架依赖。全工程仅 astra-mcp 直接引入 MCP starter。 | DbMigrationTest 真库核验 23 张核心表和索引，含 Mock 表的业务 schema 外键数为 0。扫描 2 份 DDL 与 17 份 Mapper XML，未发现物理外键、禁用方言、空串等值判断或参数拼接。生产 Java 扫描未发现业务 SQL 或全局 SSL 设置。 |
| 2026-12-16 | M7-4 脱敏核查 | 检查 Git 跟踪及未跟踪文件、验收日志、模块 JAR 和 142 个内嵌库，按密钥特征和本地非示例凭据比对，未检出项目凭据泄漏。 | MCP 切片通过日志及全量日志均未检出测试手机号或私密备注标记。PEM 扫描命中的 3 个完整块均为同一份 Netty 内置材料，netty-handler 4.1.130.Final 与 Maven 缓存逐字节一致。未向工作区写入真实密钥。 |
| 2026-12-16 | M7 独立审查修复（1 Blocker、2 Major、3 Minor） | 轮询改用扁平 Schema，至少提供一项，双参在本人名下联合匹配。运行时改用普通事务，首次审批与审计原子提交，建会话时核对预检修订。回执保留 receipt_id 和 receiptId，整数转字符串，过滤手机号与自由文本。无参调用接受 null，关闭 MCP 后匿名请求返回 404。停用底层工具保留授权并停止披露与执行，重新启用时在配置锁内校验兜底。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=McpWriteIntegrationTest,McpAdminIntegrationTest,McpIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 8 项通过，零跳过。真库验证另一连接持有审批配置锁时仍可提交、审计失败回滚、单参和匹配双参成功、空对象 E_RELATION、本人两单错配 E_FORBIDDEN、12 位流水与 19 位整数雪花号保真、停用后缺兜底无法恢复。 |
| 2026-12-16 | M7 复审前全量回归 | 新增 1 项真库并发与轮询集成测试，扩展已有的真实 HTTP 回执、端点开关和后台审批覆盖用例。全量日志未检出 MCP 测试手机号和私密备注标记。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 4 分 34 秒，13 个项目成功，64 份 Surefire XML 与 Maven 汇总均为 262 项通过，失败、错误、跳过和编译警告均为 0。`npm --prefix astra-web test && npm --prefix astra-web run build` 47 项通过，零跳过，Vite 构建成功。未提交，交独立 Reviewer 复审。 |
| 2026-12-16 | M7 开发文档 [x] | 新增 [MCP 工具开发实战](mcp-tool-guide.md)，从 README 和学习指南进入。示例涵盖插件注册、管理员授权、员工调用、审计与关闭、声明式 HTTP 发布、异步审批和客户端接入。示例代码只在临时工程中安装，仓库业务代码与初始工具数不变。 | 从 Markdown 提取 Java 代码并注册到临时工程，运行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am -Dtest=DepartmentMcpIntegrationTest,AdminCatalogIntegrationTest,McpAdminIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 4 项通过，打包成功。另在随机端口、隔离 schema 下执行文档 curl / jq 命令，验证本人部门、掩码电话及请假单 COMPLETED 回执，未调用远程模型。原工程同一 Maven 命令改用 `-Dtest=McpIntegrationTest,McpAdminIntegrationTest,McpWriteIntegrationTest`，8 项通过，零跳过。 |
| 2026-12-21 | M8 架构规格升级（v1.5） | 经负责人访谈拍板，升级 `docs/agnes-java-spec.md` 至 v1.5 并同步 `AGENTS.md`、`docs/REVIEWER.md`、`docs/PROGRESS.md`：1. `astra-hr` 模块升级重命名为多业务系统扩展层 `astra-extend`，在 `hr` 同级新增 `com.company.hrms.astra.recruit` 招聘扩展包（轻量双模式 `RecruitGateway`：`mock` 纯内存确定性数据不建模拟表 + `http` 适配预留）与只读工具 `recruit_recent_resumes`（查询上海时区近 30 天候选人简历，极简可选 `keyword` 入参，`MANAGER / HRBP / ADMIN` 部门隔离与候选人手机号脱敏）；2. 界面文案与预置“助手”全面升级为“xxx场景”（新增 `招聘管理场景` `recruit-talent`，存量未手工改名的旧出厂名称启动幂等平滑升级，底层 `agents / agent_id` 保持兼容）；3. MCP 服务重构为按场景独立端点 `POST /mcp/{agentId}` + 纯场景级暴露开关 `mcp_scene_exposures`（仅披露该场景当前 `active_revision` 绑定工具集，写会话与审计直接绑定所属场景 `agent_id`） | 文档修订就绪，待 Codex 从 `M8-1` 开始按切片推进并经 Reviewer 逐轮验收提交 |
| 2026-12-21 | M8-1 模块迁移 [x] | 将 astra-hr 目录及四处 POM 的模块坐标更新为 astra-extend，保留 hr 包及内核依赖边界。 | Maven 开启 failOnWarning，定向运行 astra-server 及上游 HrReadToolsTest，12 个项目构建成功，3 项通过。 |
| 2026-12-21 | M8-1 招聘只读工具 [x] | 内存生成六部门样本，插件统一执行上海日期闭区间、关键词和可信部门并集复核。简历在构造时经过 FieldMask，工具返回不可信摘要。 | Maven 开启 failOnWarning，RecruitResumePluginTest、DeclarativeHttpToolTest 共 6 项通过，含上海零点、第 30/31 天、未来日期、同日排序及真库 HRBP 范围。 |
| 2026-12-21 | M8-1 网关与装配 [x] | 两套 Profile 默认 mock。HTTP 使用独立 RestClient、Resilience4j 2.3.0 TimeLimiter 与 CircuitBreaker，精确白名单、禁跳转和重试。预留 POST /resumes/recent，接受简历 JSON 数组，凭证可选。 | Maven 开启 failOnWarning，HttpRecruitGatewayTest、ApplicationProfilesTest、AdminCatalogIntegrationTest、McpAdminIntegrationTest 共 12 项通过，含回环身份透传、SSRF 拒绝、响应体停滞、熔断和 5 个插件、17 个工具的目录验证。 |
| 2026-12-21 | M8-1 场景与存量迁移 [x] | 沿用目录事务，以场景 ID 和旧出厂名称原子匹配，保留自定义名称、草稿和历史修订。招聘管理场景仅绑定简历只读工具。 | Maven 开启 failOnWarning，HrExtensionRuntimeTest 与 ServerIntegrationTest 共 9 项通过，另新增 HRBP 完整会话定向测试 1 项通过，验证模型与账本脱敏。 |
| 2026-12-21 | M8-1 全量验收 [x] | Maven 依赖树确认内核四模块保持原有依赖，未引入招聘、Spring 或 MCP 依赖。13 个生效 POM 中仅 astra-server 启用 repackage。未修改 DDL、MCP 路由或前端，未访问真实招聘系统。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 6 分 30 秒，13 个项目成功。Maven 与 66 份 Surefire XML 均为 273 项通过（较 M7 增加 11 项），编译警告、失败、错误、跳过均为 0。全量日志未检出招聘样本手机号或回环令牌。 |
| 2026-12-21 | M8-1 复核 [x] | 全量运行中原有 AstraMcpHandler 出现弃用 API 的 INFO 提示。ModelRoutingIntegrationTest 停机时 SessionRunner.recover 出现一次 Hikari 连接告警，未影响断言。 | 单独复跑 ModelRoutingIntegrationTest，2 项通过，未复现告警，不重复计入全量。Compose 三服务均为 healthy，git diff --check 通过。 |
| 2026-12-21 | M8-2 存储与保留期 [x] | 场景开关默认关闭，调用审计增加非空场景标识与时间复合索引。沿用 90 天分批清理，永久保留场景开关。 | 开启 failOnWarning 定向运行 DbMigrationTest、DbRetentionCleanupTest，7 项通过。openGauss A 模式验证 23 张核心表、0 外键、重复初始化与过期数据清理。 |
| 2026-12-21 | M8-2 审批覆盖 [x] | MCP 复用当前场景的审批规则。发布、启停与规则变更共用配置锁，缺口按工具和场景返回。 | 开启 failOnWarning 定向运行 DbApprovalCoverageTest、DbApprovalStoreTest，9 项通过，含发布回滚、停用保留开关、恢复复核与跨连接互斥。 |
| 2026-12-21 | M8-2 管理 API 与按场景 MCP [x] | 目录按当前场景快照校验指纹、角色与启停。写会话绑定实际场景及修订，轮询联合校验本人、场景和审批标识。SDK 协议版本改用 ProtocolVersions。 | 开启 failOnWarning 定向运行 McpAdminIntegrationTest、McpIntegrationTest、McpWriteIntegrationTest、RetentionJobIntegrationTest，11 项通过。验证双开关、路径隔离、简历与工资条脱敏、无配置锁挂起、审计失败回滚、跨副本唤醒及查单对账。 |
| 2026-12-21 | M8-2 存量库升级验证 [x] | 仅 v1.4 存量库由 DBA 停旧副本、备份旧开关后执行 schema/upgrade-mcp-v1.4-to-v1.5.sql，再执行 astra-schema.sql。旧审计沿用原虚拟标识 astra.mcp，移除旧工具开关，不推导场景授权。新库只运行基线脚本。 | DbMigrationTest 5 项通过，隔离 schema 验证存量审计保留、无列默认值、新场景零授权。 |
| 2026-12-21 | M8-2 全量验收 [x] | 基于 cbb8c0d，在本地 openGauss 5.1 A 模式隔离 schema、Redis 6.2.20、ES 7.17.24 验证。另验证单独发布 HTTP 工具不改变场景快照。扫描 3 份 SQL 脚本与 17 份 Mapper XML，未检出物理外键、禁用方言、空串判断或参数拼接。未改 astra-web，未提交。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 6 分 43 秒，13 个项目成功。Maven 与 66 份 Surefire XML 均为 277 项通过（较 M8-1 增加 4 项），失败、错误、跳过、编译警告与 SDK 弃用提示均为 0。运行时 2 条 WARN 和 3 条 ERROR 来自预期的检索配置拒绝、模拟 401 及缺审批兜底启动拒绝测试。日志未检出测试手机号或私密备注，`git diff --check` 通过。 |
| 2026-12-22 | M8-2 审查修复 · 审批兜底 [x] | 恢复对所有启用场景冻结写绑定的兜底检查。底层停用只暂停 MCP 披露与调用，Web 冻结绑定仍受保护。停用场景保留暴露开关，撤销专属规则后重新启用返回 409，补回规则后可恢复。 | 开启 failOnWarning 定向运行 DbApprovalCoverageTest、DbApprovalStoreTest、McpAdminIntegrationTest，11 项通过。 |
| 2026-12-22 | M8-2 审查修复 · 幂等升级 [x] | 取代先前的一次性升级流程。init-schema=true 时先运行升级脚本，再运行核心和模拟基线。仅对缺列的旧审计表补列，锁内复查，历史调用归入 astra.mcp，移除临时默认值及旧工具开关表。关闭初始化时不执行脚本。 | 开启 failOnWarning 定向运行 DbMigrationTest，6 项通过。openGauss 5.1 A 模式验证空库、旧库自动升级、连续两次执行、已有场景审计不变及关闭初始化。 |
| 2026-12-22 | M8-2 审查修复 · 保留场景标识 [x] | 管理端创建场景时在写入前拒绝 astra. 前缀，防止与历史桥接会话及审计共用标识。 | 开启 failOnWarning 定向运行 AdminCatalogIntegrationTest，3 项通过。验证系统前缀返回 400 E_RELATION 且未生成草稿，相近合法前缀可用。 |
| 2026-12-22 | M8-2 审查修复 · 修订与端点边界 [x] | 真实场景首事件必须含有效的正整数修订，否则加载执行体前拒绝并返回 E_LEDGER_INTEGRITY。保留 M7 虚拟场景缺省修订兼容。目录构造器与路由共用固定路径检查，MCP 关闭时仍生效。 | 开启 failOnWarning 定向运行 DbMcpCatalogTest、SessionRuntimeFactoryTest、McpWriteIntegrationTest、McpIntegrationTest，11 项通过。 |
| 2026-12-22 | M8-2 审查修复 · 全量回归 [x] | 1 项 Blocker、2 项 Major 与 2 项 Minor 已修复。升级脚本仅清理当前业务 schema 的旧工具开关表，复跑 DbMigrationTest 6 项通过。3 份 SQL 脚本、17 份 Mapper XML 静态检查及 `git diff --check` 通过。未修改 astra-web，未提交。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 5 分 01 秒，13 个项目成功。Maven 与 68 份 Surefire XML 均确认 282 项通过（新增 5 项），失败、错误、跳过、编译警告和 SDK 弃用提示均为 0。运行时 2 条 WARN 和 3 条 ERROR 已核对为非法检索配置、模拟 401、缺少审批兜底的预期负例。 |
| 2026-12-22 | M8-3 工作台文案 [x] | 对话、Trace、场景编排、审批、用量与审计统一展示场景，保留助手发言者、agents 资源及修订字段。 | 前端 49 项与 Vite 构建通过，含 Vue 服务端渲染断言。Maven 开启 failOnWarning 定向运行 astra-ledger 及上游，88 项通过。 |
| 2026-12-22 | M8-3 场景暴露与审计 [x] | 按场景展示服务端路径、角色、版本、绑定工具与风险。未发布、停用、无兜底时禁止开启，保留撤销入口。审计支持场景与人员、工具、结果联合分页。 | 前端 51 项和 Vite 构建通过，McpAdminIntegrationTest 真库 2 项通过。 |
| 2026-12-22 | M8-3 配置与接入指南 [x] | MCP 服务版本为 1.5.0，两个 Profile 复用已有招聘网关参数。补全环境示例、Helm 可选 Secret、存量升级顺序及按场景发布、授权、审计与轮询示例。 | ApplicationProfilesTest、McpIntegrationTest 共 9 项通过，含 initialize 版本断言。Helm 3.17.3 严格 lint 通过。 |
| 2026-12-22 | M8-3 全量回归 [x] | `npm --prefix astra-web test && npm --prefix astra-web run build` 通过 51 项，零新增依赖。另用 Vue 内存渲染器验证面板风险提示、开关守卫、筛选和本人跳链。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 5 分 03 秒。13 个项目成功，Maven 与 68 份 Surefire XML 均确认 282 项通过，失败、错误、跳过、编译警告均为 0。2 条运行时 WARN 与 3 条 ERROR 对应非法检索配置、模拟 401 和缺少审批兜底的预期负例。 |
| 2026-12-22 | M8-3 单 JAR [x] | `mvn -B -ntp -Pweb -DskipTests package` 成功。12 个模块 JAR 中仅 astra-server 含 BOOT-INF 和 Boot 启动清单。内嵌静态目录与 dist 的 5 个文件逐字节一致。 | 首次按 Started 日志读目录时预置场景尚未就绪。新建隔离环境，等待 readiness 为 UP 后通过实包 HTTP 验收，覆盖静态资源、4 个场景默认关闭、401/404、招聘角色与部门隔离、手机号掩码、四条件审计、撤销授权，以及指南中以 hr_my_profile 创建、发布和调用演示场景。仅用本地 Mock，已清理临时测试数据。 |
| 2026-12-22 | M8-3 部署与合规 [x] | `helm lint --strict deploy/helm` 通过。默认、双档模型与自定义前缀及招聘 HTTP、仅内网模型并关闭 MCP 三组 `helm template` 各核验 69 个唯一环境变量及可选 Secret，8 组非法覆盖均被拒绝。文档本地链接和 Shell 语法检查通过。 | 内核四模块编译依赖树与源码边界通过，保留规格内 networknt 校验器。DbMigrationTest 验证 A 模式 23 张核心表、0 外键。3 份 SQL 与 17 份 Mapper XML 未检出禁用方言、空串等值或参数拼接。工作区（排除本地协议）、日志、Web 产物与 JAR 扫描未发现真实项目凭据泄露。既有示例与模拟数据命中未进入日志，Netty 和 Tomcat 的密钥标记来自与 Maven 缓存一致的依赖。git diff --check 通过，未提交。 |
| 2026-12-22 | v1.6 规格定稿与 M9 规划 | 完成 `docs/agnes-java-spec.md` v1.6 全量定稿：确立四类 `ToolMeta.EffectKind { NONE, LOCAL, INTERACTIVE, OUTWARD }` 与 `DecisionSnapshot.Kind.USER_QUESTION`；在 `astra-extend` 同级 `workspace` 包规划双插件共 14 个工具（`workspace.files` 10 工具 + `workspace.common` 4 工具）；锁定全套前端 UI 规格（按需引入 `echarts/core` 与安全 `marked`，`ui_render` 对话内嵌四类视图含清洗后 `raw_echarts`、单一固定 `todo` 实时进度条、交付物与“我的文件”抽屉在线预览 + 下载、`ask_user_question` 与底部输入框双向打通防死锁）。 | `git diff --check` 格式核验通过，待开始 M9-1 |
| 2026-12-22 | 私有协议引用修订 [x] | 仅忽略本地协议文件。README、AGENTS、PROGRESS 和 REVIEWER 已说明授权获取方式及缺少原文时可查阅的架构规格。 | `git check-ignore -v` 命中指定文件，4 个相似路径未被忽略。14 处相对链接均指向已跟踪文件。`mvn -B -ntp -Dmaven.compiler.failOnWarning=true test` 通过 282 项，失败、错误、跳过和编译警告均为 0。`git diff --check` 通过。 |
| 2026-12-22 | M9-1 工具元数据 [x] | 补齐 E_QUOTA、分级约束、旧构造与 JSON 缺省推导。原测试夹具中非外向 HR 写改为脚本审批，保留查单和围栏断言。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过，含 25 项 SPI 和 17 项脚本测试。 |
| 2026-12-22 | M9-1 版本绑定 [x] | 兼容旧代码工具策略摘要并保持版本比对。POI 5.4.0、PDFBox 3.0.4 仅由扩展直接引入。 | 开启 failOnWarning 定向运行 ToolContractsTest、DeclarativeHttpToolTest、HrExtensionRuntimeTest，通过服务及上游编译与测试。 |
| 2026-12-22 | M9-1 本地写与澄清 [x] | LOCAL 原键恢复，异常直接结算。本人问答独立校验选项与资格，消费和结果同批提交，调度查询识别已作答提问。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过，脚本测试 20 项，含宕机、配额、越权、重复答复、作答和跳过。 |
| 2026-12-22 | M9-1 时间轴和动态待办 [x] | 纯投影交付、计划、提问与视图，未完结步骤以不可信数据进入动态尾段。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-testkit -am test` 通过，脚本 21 项，覆盖计划替换与三步前缀哈希不变。 |
| 2026-12-22 | M9-1 沙箱与本地回执 [x] | 按用户共享卷写锁串行校验实际增量，隐藏临时文件并校验回执摘要。 | 开启 failOnWarning 定向运行 UserSandboxTest，2 项通过，含软链、越界、限额、改名前后恢复和重复软删。 |
| 2026-12-22 | M9-1 文档引擎 [x] | Excel 使用 POI 事件流和 StAX，Office 全条目预检，PDF 按页读取并限制缓存。 | 开启 failOnWarning 定向运行 DocumentCodecTest，3 项通过。首次生成 PDF 字体缓存有本机字体告警，不影响文本提取。 |
| 2026-12-22 | M9-1 流式表格 [x] | CSV 按逻辑记录处理引号和换行，Excel 共享行读取器。分组累加并使用有界优先队列排序。 | 开启 failOnWarning 定向运行 TableQueryTest，2 项通过。验证六种聚合、HALF_UP、多条件、指定 Sheet、100000 和 100001 行。 |
| 2026-12-22 | M9-1 文件插件 [x] | 注册 10 个全角色 L2 工具，支持子串、glob、限长和限时正则、交付物与表格统计。 | 开启 failOnWarning 定向运行 WorkspaceFilesTest，3 项通过，验证 10 MiB + 1、原文保留、错误隔离及文件生命周期。 |
| 2026-12-22 | Astra 会话 UI 设计稿 [x] | [独立原型与 4 张界面图](astra-ui/README.md) 参考本机 Agnes，涵盖新对话、简历趋势与文件交付、执行轨迹和真实 iframe 布局。仅含本地示例数据，沿用 embed=1 设计，未改生产界面或推进 M9 开发状态。 | 浏览器核验 360、448、560 px 嵌入及预览抽屉。前端 Node 24.20.0 运行 node --test 通过 51 项，本次 mvn -B -ntp -Dmaven.compiler.failOnWarning=true test 通过 292 项。 |
| 2026-12-22 | M9-1 通用插件与自动装配 [x] | 四个通用工具独立挂载，算术仅使用 BigDecimal，日期差与近似工作日左闭右开且只排除周末。原生图表限定键名并强制富文本提示。 | 开启 failOnWarning 定向运行 WorkspaceCommonTest、WorkspaceFilesTest 和 AdminCatalogIntegrationTest，9 项通过，验证七插件目录。 |
| 2026-12-22 | M9-1 真库续跑与依赖边界 [x] | openGauss 真库发布含写入、提问和交付物的场景，未配置审批兜底。验证自由文本、调度查询与重建运行时续跑。排除 PDFBox 的重复日志桥。 | 定向 HrExtensionRuntimeTest 新增用例及 WorkspaceCommonTest 共 4 项通过。`mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-protocol,astra-spi,astra-ledger,astra-core -am dependency:tree -Dscope=compile` 仅原有模块、Jackson、networknt 及传递依赖，无 Spring、存储框架、POI 或 PDFBox。 |
| 2026-12-22 | M9-1 边界复核 [x] | 旧读写快照按原策略摘要恢复并拒绝篡改，JSON 编辑提交前验证格式。无状态目录对本人提问默认拒绝，完整场景门控留在 M9-2。 | 开启 failOnWarning 定向运行工作区全套测试与新增真库用例，14 项通过。 |
| 2026-12-22 | M9-1 配额及中断恢复 [x] | 保留 POI 包装后的 E_QUOTA。恢复时重新核算可用空间并清理超额临时文件，回收站已有回执对应文件时保护重建的原路径。 | 定向 WorkspaceFilesTest、UserSandboxTest、DocumentCodecTest 共 10 项通过。本机临时目录 1 GiB 配额仅余 16 字节时，8 路并发写入 1 成功、7 次 E_QUOTA，另一用户占用为 0。 |
| 2026-12-22 | Astra 淡蓝版 UI 与轨迹设计 [x] | [更新原型和 4 张界面图](astra-ui/README.md)。对齐参考图的运行摘要、分类搜索、输入/模型/工具时间轴及按轮次展开的事件明细，模型请求抽屉展示示例数据。仅设计稿，未修改生产页面。 | 浏览器验证筛选、空结果重置、请求对比及 360/448/560 px 嵌入。Node 24.20.0 前端测试 51 项通过。首次 Maven 运行在 SPI 测试发现阶段中断，重跑 mvn -B -ntp -Dmaven.compiler.failOnWarning=true test 通过 301 项，零失败、错误和跳过。 |
| 2026-12-22 | M9-1 全量验收 [x] | 本机 3 个独立 JVM 争用最后 16 字节配额，1 次成功、2 次 E_QUOTA，重复执行成功请求后仅 1 个文件及 1 份回执。生产 SFS 未实挂。双插件按场景选装，未改 astra-web。 | 首轮 McpIntegrationTest 访问本机 ES7 超时。确认服务健康后不调整超时、不跳过用例，重新执行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test`，13 个构建项目全部成功（6 分钟）。Maven 与 Surefire XML 交叉核对 303 项通过，0 失败、0 错误、0 跳过、0 编译警告。运行日志 2 条 WARN 和 3 条 ERROR 来自无效检索配置、模拟 401 及缺审批兜底负向测试。依赖树和 `git diff --check` 通过。 |
| 2026-12-22 | Astra 会话设计稿精简 [x] | [更新原型和 5 张界面图](astra-ui/README.md)。首页、会话及 iframe 将模型选择移至输入区下方、发送按钮左侧，移除助手头像和点赞点踩。「我的文件」隐藏空间用量，保留完整文件名、预览和下载。未改生产页面。 | 浏览器验证草稿保留、历史模型不变、文件预览与 360/448/560 px 嵌入。Node 24.20.0 前端测试通过 51 项，mvn -B -ntp -Dmaven.compiler.failOnWarning=true test 通过 303 项，零失败、错误和跳过。 |
| 2026-12-22 | M9-2 文件 REST 与双环境 [x] | 共用 UserSandbox 写锁和 WorkspaceDocuments 读取器，按格式验证上传，流式附件下载、软删释放配额。同步 §17.1 工作区参数及 MCP 1.6.0。 | 开启 failOnWarning 定向运行 WorkspaceFileIntegrationTest、ApplicationProfilesTest、DocumentCodecTest、UserSandboxTest、WorkspaceFilesTest、McpIntegrationTest，20 项通过。真实 HTTP 验证同名编号、伪造格式与压缩炸弹拒绝、20 MiB + 1 和 1 GiB 配额 413、路径隔离、四类预览、下载与回收。 |
| 2026-12-22 | M9-2 附件及本人作答 [x] | 文件引用只带元数据，复用内核修订、本人及选项校验与 DbEventStore 提交后 Redis WAKE。本人提问不发审批角标广播。复核 ApprovalMapper、DecisionIndexMapper、ReconciliationMapper 与 SessionMapper 的 kind 过滤。 | WorkspaceQuestionIntegrationTest、DbNotificationsTest 共 2 项通过。两副本真库验证停掉接收端调度后卡片、自由文本、跳过均由另一副本续跑，含换版锁定、403、409、错误选项、待办及对账隔离。 |
| 2026-12-22 | M9-2 MCP 场景门控 [x] | 在审批配置锁内检查全部冻结绑定，受阻时只提交 REJECT_EXPOSURE 审计并返回 400 E_RELATION 和 blockedTools。已暴露场景发布与回滚同锁检查。 | 开启 failOnWarning 运行 McpAdminIntegrationTest、DbApprovalCoverageTest、DbMcpCatalogTest，9 项通过。真库覆盖两类工具、旧开关、调用拒绝审计、零会话及发布回滚。 |
| 2026-12-22 | M9-2 工作区保留期 [x] | DB 分批事务提交后沿用 ShedLock 和用户写锁巡检。用户文件按修改时间、回收按槽位移入时间判断，保留待改名临时文件、锁和保留目录。不跟随软链。 | 开启 failOnWarning 运行 UserSandboxTest、RetentionJobIntegrationTest、DbRetentionCleanupTest、DbMigrationTest 共 14 项通过，覆盖真实锁竞争、坏目录隔离、保留时间边界与 23 张核心表零外键。 |
| 2026-12-22 | Astra 原型附件入口与导航 [x] | [设计稿](astra-ui/README.md) 在首页、会话及 iframe 的加号菜单提供本机多选与工作区引用，可移除附件并保留输入。文件引用只在当前页面暂存。关闭审批中心及角标展示，保留恢复开关和生产流程。 | 浏览器验证本机多选、混合引用、移除和 360 px 嵌入，检查 7 种扩展名、同名和 20 MB 边界。Node 前端 51 项通过。首次 Maven 运行期间缺失编译产物，复制当前源码到临时独立目录重跑 mvn -B -ntp -Dmaven.compiler.failOnWarning=true test，305 项通过，零失败、错误和跳过。 |
| 2026-12-23 | M9-2 全量验收 [x] | 12 月 22 日晚在 OrbStack 隔离 schema、Redis 频道及 ES 索引运行，次日复核三服务 healthy。用本地临时目录模拟共享卷，未实挂生产 SFS。另验 26 MiB multipart 整体超限返回 413、中文文件名、禁止通过提问入口跳过业务审批。本地工作区路径加入 Git 忽略。未改 astra-web 或 DDL，未提交。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 6 分 32 秒，13 个项目成功。Maven 与 76 份 Surefire XML 均为 307 项通过（新增 4 项），0 编译警告、失败、错误或跳过。运行时 3 条 WARN、3 条 ERROR 对应检索配置拒绝、损坏沙箱隔离、模拟 401 及缺审批兜底负例。全量日志未检出文件正文测试标记。3 份 SQL 与 17 份 Mapper XML 扫描及 `git diff --check` 通过。 |
| 2026-12-23 | M9-3 CSV 表格预览 [x] | 预览传 sheet=CSV 时复用 CsvRows 按逻辑记录分页，保留默认文本预览与 file_read 行号契约。 | Maven 开启 failOnWarning 定向运行 WorkspaceFileIntegrationTest 通过，含带引号跨行字段、下一页偏移与原文本模式。 |
| 2026-12-23 | M9-3 Java 全量回归 [x] | 本机 OrbStack 的 openGauss 5.1 A 模式、Redis 6.2.20、ES 7.17.24，隔离 schema、频道与索引。运行时 3 条 WARN、3 条 ERROR 已核对为检索配置拒绝、损坏沙箱隔离、回环模型 401 及缺审批兜底负例。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 6 分 15 秒，13 个构建项目成功。76 份 Surefire XML 共 307 项，0 编译警告、0 失败、0 错误、0 跳过。 |
| 2026-12-23 | M9-3 工作台与管理后台 [x] | 锁定 echarts 6.1.0、marked 17.0.6。两种入口共享文件抽屉，表格预览按真实偏移翻页。提问卡和输入框共用本人作答接口，SSE 投影同步期间禁止排队。MCP 同时校验 blockedTools 和工具分级，保留关闭入口。 | `npm --prefix astra-web test && npm --prefix astra-web run build` 通过 70 项（新增 19 项，含 Vue 内存挂载、丢失回执重试防误答和两类图表 PNG 导出测试），Vite 构建无告警。Java 全量 307 项通过。 |
| 2026-12-23 | M9-3 单可执行 JAR [x] | `mvn -B -ntp -Pweb -DskipTests package` 后检查 Manifest、BOOT-INF、内嵌配置和 HTTP 返回字节。最后一次前端调整后重新构建、打包和启动。 | 12 个模块 JAR 中仅 astra-server 可执行，8 个静态资源与 dist 文件集合和字节逐一相同。`java -jar` 就绪探针 UP，上传、用量、分页预览、跨用户隔离、下载字节和 attachment / nosniff 校验通过。 |
| 2026-12-23 | M9-3 实包对话 [x] | 独立 schema、Redis 通道、ES 索引和临时工作区。回环模型 7 次请求，首轮仅含附件引用，提问挂起后他人回答返回 403，本人 freeText 唤醒。 | 7 插件 31 工具。发布临时场景后 blockedTools 命中 LOCAL 和 INTERACTIVE，拒绝开启 MCP。任务更新 → 提问 → 文件生成 → 双轴图 → 定稿交付 → 单一计划完成 → IDLE，报告下载一致，Trace VERIFIED。 |
| 2026-12-23 | M9-3 工作台复核 [x] | 浏览器访问实包独立门户和 `?embed=1`，检查文件入口、任务摘要、已答卡、双轴图、助手 Markdown、定稿卡及右侧预览和配额。 | 两种页面均显示图表。点击 PNG 后浏览器下载事件超时，未确认文件落盘。组件测试替换画布接口，验证两类图表的 2 倍分辨率、PNG 参数、文件名、链接触发和资源释放。 |
| 2026-12-23 | M9-3 Helm 与部署 [x] | `.env.example`、README、学习指南、MCP 教程和部署说明已同步。`helm lint --strict deploy/helm` 通过，仅提示可添加图标。 | `helm template astra deploy/helm` 覆盖新建 RWX、已有 PVC + 双模型、单副本 emptyDir、站点 SFS + 自定义限额 + 纯内网关闭 MCP。逐组校验 76 个唯一环境变量、挂载与 Ingress 上限，11 组非法覆盖均被拒绝。未连接生产集群或真实 SFS。 |
| 2026-12-23 | M9-3 依赖与数据库 [x] | 核对四模块 POM、102 份 Java 源文件与 Maven compile 依赖树。协议沿用 Jackson，core 沿用 networknt JSON Schema 校验器，无新增外部依赖，无 Spring、MyBatis、数据库驱动、Redis、ES 或 MCP 框架。 | openGauss 5.1 A 模式迁移测试通过。复扫 3 份 SQL、17 份 Mapper XML，23 张核心表无物理外键、禁用方言、空串等值判断或业务变量拼接。 |
| 2026-12-23 | M9-3 产物与清理 [x] | 扫描 8 个前端产物、164 份日志与测试报告、12 个 JAR 和 157 个内嵌 JAR。比对本地非示例凭据、上传和生成文件的测试正文标记，Web 与日志另查手机号、工资明文等模式。 | 未发现上述泄露。PEM 标记仅来自 Netty 和 Tomcat，依赖与本机 Maven 仓库原件逐字节相同。实包退出，隔离资源及本轮临时目录已清理。`git diff --check` 通过，未执行 git commit。 |
| 2026-12-23 | M9 收官审查与 M10 规划 | 独立审查通过 M9-1 ~ M9-3 并留存本地基线 `05f755f`。结合 `docs/astra-ui/` 淡蓝版设计稿与 6 条生产防偏红线，将 M10 Web 工作台焕新升级拆解为 `M10-1`（M9 遗留 3 项细节 + 淡蓝单侧栏壳层/首屏直发/双源附件输入坞/对话与文件抽屉）与 `M10-2`（会话内 `对话 \| 轨迹` 切换/三泳道时间轴/单步请求抽屉与单 JAR 全链路验收）两个切片。 | 实跑 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 307 项通过（0 警告），`npm --prefix astra-web test && npm --prefix astra-web run build` 70 项通过，待开始 M10-1 |
| 2026-12-23 | M10-1 审查细节 [x] | 区分纯文本插值与画布字符串校验，PNG 临时挂载下载并延迟释放 URL。附件在访问沙箱前限 20 项，已答卡仅投影本人 response 快照。 | Maven 开启 failOnWarning 定向运行 WorkspaceCommonTest、WorkspaceQuestionIntegrationTest 共 5 项通过，含真库双副本、20/21 项边界、选项、自由文本和跳过。前端 73 项通过，含两类 PNG 字节及资源释放。 |
| 2026-12-23 | M10-1 门户与嵌入入口 [x] | 基于 `0f39258`。合并侧栏，保留实时审批待办、开发身份切换和管理员入口。按本人会话标题搜索，输入关键词时逐页补齐历史。审批中心与管理后台共用淡蓝配色。独立门户沿用原 Trace 链接，嵌入页隐藏。 | Vue 内存挂载验证待办 SSE、权限、折叠与抽屉、快捷键、跨页搜索和嵌入导航。零新增 npm 依赖。 |
| 2026-12-23 | M10-1 对话与文件 [x] | 首发先创建场景会话，标题取首条消息或首个附件名的前 48 个字符。首条消息回执丢失时复用已创建的会话和命令编号。附件按本人沙箱相对路径去重，仅引用元数据。助手脚注从已校验账本读取实际模型，累计当轮截至回复的运行区间，排除挂起等待。 | `npm --prefix astra-web test && npm --prefix astra-web run build` 通过 82 项（新增 12 项），Vite 构建无告警。覆盖场景锁定、双源附件、提问回显、IME、模型与草稿、插话与取消、审批跳链、MCP 只读、复制和附件预览。 |
| 2026-12-23 | M10-1 后端全量回归 [x] | 使用本地 openGauss、Redis 与 ES 进行集成测试。运行时 3 条 WARN 和 3 条 ERROR 已核对为检索配置拒绝、损坏沙箱隔离、回环模型 401 与缺审批兜底负例。 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 用时 6 分 46 秒，13 个构建项目成功。Maven 与 76 份 Surefire XML 一致，共 308 项通过，0 编译警告、0 失败、0 错误、0 跳过。 |
| 2026-12-23 | M10-1 页面复核 [x] | 用独立 WebKit 窗口加载本轮 dist 和本机模拟接口，检查 1280 px 门户、820 px 侧栏抽屉、360 px 附件菜单，以及 360 / 448 / 560 px 嵌入首屏、对话和长文件名列表。 | 各宽度页面、顶栏、输入区与文件抽屉无横向溢出。真实 ECharts 画布下载得到 1564 × 486 PNG。`git diff --check` 通过。未执行 git commit，三泳道和单 JAR 收官验收留给 M10-2。 |
