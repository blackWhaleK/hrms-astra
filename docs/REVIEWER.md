# HRMS Astra 审阅指南

独立复核变更及其影响，默认只审不改。先读[进度](PROGRESS.md)确定任务和基线，按需查[架构](agnes-java-spec.md)和[开发规范](DEVELOPER.md)。用当前实现、配置、测试和实跑结果判断行为。发现文档与代码不符时，指出具体差异和影响。

## 确定范围与验证

1. 记录基线与目标版本。用 `git status --short`、`git diff`、`git diff --cached` 核对工作区，另读相关未跟踪文件。审提交时用 `git diff <base>...HEAD`。区分本次引入与既有问题。
2. 逐文件检查，沿调用者、权限、持久化、重启恢复和消费端追到结果。对照下列相关条目，确认测试能在保护失效时失败。拒绝路径既要断言错误，也要证明未执行、未泄露或未重复落单。
3. 从仓库根目录实际运行验证。确认本机测试实例和隔离配置，避免并行清理同一构建目录。用本次各模块的 `target/surefire-reports/TEST-*.xml` 与构建摘要核对执行数、失败、错误、跳过及编译警告。核实预期集成测试确实运行，不能把零用例、环境跳过或打包成功算作验收。

| 范围 | 验证入口 |
| --- | --- |
| 全量回归 | `mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test`，需要 openGauss A 模式、Redis、ES 7。默认套件不含真实模型验收 `DeepSeekAcceptance` |
| 依赖 | `mvn -pl <模块> -am dependency:tree -Dscope=compile`，复核直接和传递依赖 |
| 工作台 | `npm --prefix astra-web test && npm --prefix astra-web run build`，核对独立门户和 `?embed=1` 的 360、448、560 px 布局 |
| 交付 | 前端构建后运行 `mvn -B -ntp -Pweb -DskipTests package`，确认仅 `astra-server` 可执行且静态资源与本轮 dist 一致。按[部署说明](../deploy/helm/README.md)验证 Helm 模板 |
| 文档 | 逐条追溯代码入口、默认值、命令和相对链接。用 `git grep` 查旧名称、删除文件及章节引用，用 `git diff --check` 查格式 |

## 按风险选查

下表末列是定位测试的起点，可按类名或文件名搜索。跨模块变更同时复核相邻边界。

### 内核、账本与隔离

| 检查点 | 应验证的行为 | 测试入口 |
| --- | --- | --- |
| 模块 | protocol 生产依赖仅 JDK 和 Jackson，spi、ledger 仅依赖 protocol。core 允许这三者及现有 networknt 校验器。四模块不得引入 Spring、MCP SDK、存储框架或驱动 | 各模块 pom.xml 和依赖树 |
| 规范化与链 | JCS 递归按 UTF-16 排序，保留数组顺序，覆盖负零和浮点边界。首条 ANCHOR、后续 CHAIN，用 `MessageDigest.isEqual` 比较摘要。AES-256-GCM 每次新建随机 12 字节 nonce，明细只以密文摘要入链 | JcsCanonicalizerTest、Aes256GcmTest、LedgerIntegrityVerifierTest |
| 追加与重放 | Reducer 无 IO、不改旧状态。提交前试算，核验序号、寄存器、决策修订和 op.state。拒绝未知且不可忽略的事件、重复开轮、无意图结算和历史篡改 | ReducerTest、DecisionReducerTest、OpStateVerifierTest |
| 回合与工具 | STEER 等到工具批次闭合，排队消息在回合边界消费。挂起、重启、切版仍沿用原场景修订、工具快照和模型。写工具连续参数错误达限后本轮禁用，读工具不熔断。检查重复提醒、T0 纠正上限和不可信信封含前后缀的 32 KiB 限制 | ConversationRuntimeTest、EffectAndHygieneRuntimeTest、ModelRoutingIntegrationTest |
| 身份与 L4 | 可信入口控制 `X-Rlzy-Id` 和 `rlzy_id`，覆盖 REST、SSE、MCP，管理接口校验 ADMIN。审批或意图前校验工具角色、Schema、目标人员和部门。工资明细仅本人按需解密，模型、Trace、MCP、日志和浏览器存储不得含明文 | ToolGateTest、ServerIntegrationTest、timeline.test.js |

### 写入、审批与恢复

| 检查点 | 应验证的行为 | 测试入口 |
| --- | --- | --- |
| 发布与审批 | 草稿并发更新检查 `expectedUpdatedAt`。发布、回滚、启停、开通 MCP 与审批组变更在配置锁下双向校验外写兜底，避免并发移除最后一条可用规则。核对审计与事务回滚 | AdminCatalogIntegrationTest、DbApprovalCoverageTest |
| 作答 | 同意和驳回均检查冻结名单与当前启用组成员交集、禁自批、到期及 `expectedRevision`。挂起释放租约，拒绝或过期不执行。本人提问仅允许本人回答或跳过，不能混入业务审批和对账 | ServerIntegrationTest、WorkspaceQuestionIntegrationTest |
| 外写 | OUTWARD 获批后、调用前提交 `effect/intent`，结算和结果同事务。区分明确拒绝与未知。超时或冷恢复只按原 effectId 查单，禁止重发。无查单端口或无法确认时写 unknown、围栏和 UNKNOWN_OUTCOME。验证同参拦截、指定只读核验或管理员对账解锁及审计回滚 | HttpHrmsIntegrationTest、ReconciliationIntegrationTest |
| 本地写 | LOCAL 按原 effectId 幂等恢复，失败直接结算，无外部审批或查单。工具和文件接口共用本人沙箱，检查路径穿越、软链、格式、并发配额、原子改名和回收。消息只引用附件元数据 | WorkspaceRuntimeTest、UserSandboxTest、WorkspaceFileIntegrationTest |
| 多副本 | 写租约校验持有者、代次和有效期。账本变更在事务提交后通过 Redis 通知，断连恢复按 seq 补拉、重算待办。复核跨副本唤醒、旧写者失效和停机排空 | DbWriterLeasesTest、DbNotificationsTest、ServerIntegrationTest |

### 外部接口、存储与交付

| 检查点 | 应验证的行为 | 测试入口 |
| --- | --- | --- |
| MCP | 默认 `POST /mcp/{agentId}`。路径与身份过滤同步，未知场景拒绝。业务工具披露和执行均复查场景开关、当前版本绑定、角色、启停和审批覆盖。LOCAL、INTERACTIVE 在开通、发布和运行时均阻断 | McpAdminIntegrationTest、McpIntegrationTest |
| MCP 记账 | 只读和预检拒绝只留脱敏调用审计，不建会话。外写绑定真实场景，`astra.mcp` 不调用远程模型、不计入 cost_daily，返回 PENDING_APPROVAL。轮询复核本人、场景和关联标识，拒绝混用不同申请的编号 | McpWriteIntegrationTest |
| 模型 | Spring AI 关闭自动工具执行，开启 streamUsage，Schema 回调拒绝执行。内网 TLS 例外仅限专属客户端。核对协议转换、并发身份隔离、异常脱敏和真实模型记账。私有协议只查授权本地副本，不摘录或提交，缺失时注明未核验项 | SpringAiChatPromptTest、XzGatewayHttpsTest、XzGatewayModelAdapterTest |
| 业务与检索 | HTTP 透传调用人，外写带幂等键。核对主机白名单、禁重定向、超时和读写查单熔断隔离。招聘复核角色、部门、上海日期边界、手机号脱敏。ES7 Template 保留兼容头、认证和权限前置过滤，BM25 不依赖向量，hybrid 用 script_score 与 RRF | DeclarativeHttpToolTest、RecruitResumePluginTest、Es7PolicySearchTest |
| 数据库与清理 | GaussDB A 模式幂等 DDL、无物理外键，检查空串、日期和方言。MyBatis XML 用 `#{...}` 绑定。ShedLock 分批清理，锁后复核租约和待处理状态，同事务先子后主。保留配置、版本、引用中内容及 cost_daily，另查工作区保留期 | DbMigrationTest、DbRetentionCleanupTest、RetentionJobIntegrationTest |
| 工作台 | 首条消息丢回执复用会话和命令，换场景另开会话。核对开发身份开关、双源附件、模型切换、插话取消、审批角标与跳链、提问回显、制度引用、MCP 只读、Markdown 和图表安全。轨迹仅展示本人 VERIFIED 快照，重验或失败关闭详情，嵌入不取轨迹 | workbench.test.js、workspaceComponents.test.js、traceWaterfall.test.js |
| 部署 | 对照 local、intranet、环境变量与 Helm。检查管理端口、探针、非 root、扩缩容、PDB、SSE 代理超时和缓冲、上传限额及多副本共享卷。模板渲染不代表站点已挂载验证 | ApplicationProfilesTest、OperationsIntegrationTest、deploy/helm/templates |

按[开发规范](DEVELOPER.md#编码约定)复核可维护性。不卡机械的单文件/单方法行数上限，允许按需合理使用 Lombok；前端禁止引入 TypeScript 及重型第三方 UI 组件库。职责混杂、复杂嵌套、散落协议常量、吞异常、占位实现或日志泄密即使测试通过也要指出。

## 结论与交接

1. **结论**写明通过、有条件通过或打回修复。关键验证受阻时说明缺口，不宣称通过。
2. **问题**按阻断、重要、建议排序。每项附相对路径与行号、触发条件、影响、最小修复及回归断言。没有发现时写明剩余风险。
3. **证据**列出审查范围、实跑命令、耗时、测试统计、依赖结论和未验证项，隐去敏感数据。
4. **下一步**给出可直接交给开发者的修复或推进指令。按项目分工，审查通过后由审阅者留存本地基线。遵守本次任务的提交范围与授权，只暂存已审文件，不推送远端。
