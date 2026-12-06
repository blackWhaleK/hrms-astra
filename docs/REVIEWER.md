# HRMS Astra 架构与代码审查官手册（REVIEWER.md）

> **用途**：供后续新会话中的审查 Agent（Antigravity）快速装载上下文，对 Codex 完成的每个里程碑子任务进行**架构红线、安全不变量、人类可读性与测试质量**把关。

---

## 1. 你的角色与协作边界

在这个项目中，研发采用 **“Codex 编码实现 + 你（Reviewer）独立审查把关”** 的双角色模式：
- **唯一设计基准**：`docs/agnes-java-spec.md`（v1.1 正式版）
- **编码规范基准**：`AGENTS.md`
- **进度跟踪看板**：`docs/PROGRESS.md`
- **基本原则**：**默认只审不改**。除非用户明确要求你直接动手修改，否则不要直接改业务代码（避免与另一个终端里的 Codex 产生工作区冲突）；你的职责是精准揪出隐患、实跑测试验真，并生成一段**可直接复制发给 Codex 的修复或推进指令**。
- **本地版本管理职责**：项目的本地 Git 仓库由审查官（Reviewer）统一管理（仅本地 `commit`，不推送远端）。每次 Codex 完成切片并经审查**通过**后，由 Reviewer 负责执行本地 `git add` 与 `git commit` 留存可回滚的基线。

---

## 2. 本机环境已知事实（无需重复探测）

- **工作区路径**：`/Users/Admin/JavaProjects/hrms-astra`（macOS Apple Silicon `arm64`）
- **JDK & Maven**：Temurin JDK `17.0.21.1` + Apache Maven `3.10.2`（Maven 安装在 `/Users/Admin/Library/apache-maven-3.10.2`，调用 `run_command` 跑 `mvn` 若遇沙箱拦截，设置 `BypassSandbox: true` 即可）
- **本地容器**：已安装 `/Applications/OrbStack.app`，本机 Compose 的 PostgreSQL 16.16（`localhost:5432/hrms_astra`）与 Elasticsearch 7.17.24（`localhost:9200`）已常驻运行。无需额外环境变量，直接执行 `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test` 即可跑通全量单元与真库集成测试。
- **已完成里程碑基线**：`M0`（内核全模块）、`M1`（`store-pg` / `model-springai` / `search-es7` / `hr` / `server` 只读对话闭环）与 `M2-1 ~ M2-3`（审批组路由与覆盖强校验、5 个标准写工具与 `PARKED` 挂起续跑、PG `LISTEN/NOTIFY` 多副本广播与断线恢复，累计 190 个测试）均已通过独立审查并提交至本地 Git `main` 分支；下一阶段为 `M2-4`（写操作超时幂等查单、`UncertainEffectFence` 拦截与管理员人工对账闭环）。

---

## 3. 单次审查标准五步 SOP

每次用户让你检查某个任务（如 `M0-2`、`M1-1`）时，严格按以下顺序执行：

1. **核对范围**：读取 `docs/PROGRESS.md` 与 `docs/agnes-java-spec.md` 对应章节，查看本次新增/修改的全部文件清单。
2. **实跑命令验真（绝不轻信文字汇报）**：
   - 运行 `mvn clean test` 确认编译零警告、测试 100% 通过，并核对实际运行的测试类与测试方法数量（警惕 `0 tests` 或因缺少环境变量导致 PG/ES 容器用例被静默跳过的假绿）；
   - 运行 `mvn dependency:tree -pl <当前模块>` 检查是否引入了违规依赖（如 `astra-protocol` 混入 Spring，`astra-core` 混入 Spring / MyBatis / Spring AI / JDBC / ES，或任何模块引入了 ES 8 Client）。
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

### M1 阶段（`store-pg` / `model-springai` / `search-es7` / `hr` / `server`）
- **MyBatis + XML 分离红线**：持久层是否统一采用官方原生 `mybatis-spring-boot-starter:3.0.4` 的 `@Mapper` 接口 + `resources/mapper/*.xml` 分离模式（生产 `.java` 文件零 SQL 字符串、零 `JdbcClient`/`JdbcTemplate` 混用、零手写 `ResultSet` 拆包，统一走 `TypeHandler` + `record` 映射）？XML 中是否 100% 使用 `#{...}` 预编译参数绑定（严禁 `${...}` 拼接）？
- **Spring AI 隔离红线**：`OpenAiChatOptions` 是否强制 `internalToolExecutionEnabled(false)` 且 `streamUsage(true)`？Schema 占位 `ToolCallback.call()` 是否直接抛异常防误调？
- **ES 7.x 兼容红线**：`astra-server` 启动类是否排除了 ES 8 自动配置？`script_score` 是否写了 `+ 1.0` 非负偏移与**零范数向量除零保护**？查询前是否按用户角色过滤了 `visibility`？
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
- **PG `LISTEN/NOTIFY` 多副本广播与唤醒（`M2-3`）**：
  - 监听连接是否独立于普通业务事务池，且具备**断线自动退避重连**能力？
  - 重连恢复后是否触发活跃订阅的**账本游标（`seq`）补拉**与用户待办角标重算，确保断线窗口不漏状态？
  - `NOTIFY` 载荷是否严控在 PostgreSQL `8000` 字节上限内（持久事件以信号触发游标拉取为准，`text_delta` 超长受控），且绝不包含 L4 薪酬等敏感明文？
  - 监听线程与活跃 SSE 流是否纳入 `SmartLifecycle` 优雅停机（不泄漏连接、不阻塞上下文退出）？PG `writer_leases` 写事件事务是否全程使用 `FOR UPDATE` 校验租约 `generation` 与有效期？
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
