# HRMS Astra 开发指南

先读[进度](PROGRESS.md)，确认本次目标和已有改动。按[架构设计](agnes-java-spec.md)定位入口，沿实现、配置、SQL 和测试核对行为。下面是修改要求，现有行为以检出的代码为准。

## 工作方式

1. 一次完成一个可独立验证的变更。先界定调用者、权限、持久化格式和失败语义。涉及旧账本、冻结修订或对外接口时，先写兼容性用例。
2. 实现与回归测试一起改。先跑受影响模块，失败时留在本切片定位原因。全量验证通过后再推进下一项。
3. 同步受影响的文档、配置示例与部署参数。在进度表勾选完成项，记录关键决定、实际命令、结果及未验证边界。交给[审核员](REVIEWER.md)独立复核。
4. 遵守 [AGENTS.md](../AGENTS.md) 中的架构红线与“停下来询问人类”边界；常规开发使用模拟数据和回环服务。

## 定位和验证

在仓库根目录执行。环境与首次安装见 [README](../README.md)。前后端测试相互独立，Maven 的 `web` Profile 只复制预构建资源。

| 改动 | 从哪里读 | 优先运行 | 容器依赖 |
| --- | --- | --- | --- |
| 事件、寄存器、回合、恢复 | `Reducer`、`OpStateVerifier`、`SessionRuntime`、`ToolBatchRunner` | `mvn -pl astra-testkit -am test` | 无 |
| 模型路由与网关适配 | `RoutingModelAdapter`、`XzGatewayModelAdapter` | `mvn -pl astra-model-springai -am test` | 无 |
| 制度索引与检索 | `Es7PolicySearchService`、`Es7PolicyQueries` | `mvn -pl astra-search-es7 -am test` | ES7 |
| 数据库、审批、并发 | `DbEventStore`、`DbApprovalStore`、[Mapper XML](../astra-store-db/src/main/resources/mapper) | `mvn -pl astra-store-db -am test` | openGauss |
| 业务插件、工作区、招聘 | `HrExtensionCatalog`、`RecruitResumePlugin`、`UserSandbox` | `mvn -pl astra-extend -am test` | openGauss、ES7 |
| API、MCP、多副本 | `RlzyIdentityFilter`、`SessionRunner`、`McpTools` | `mvn -pl astra-server -am test`（MCP 端到端测试在 server） | 全套 Compose |
| 页面与静态资源 | [生产代码](../astra-web/src)、[前端测试](../astra-web/test) | `npm --prefix astra-web test && npm --prefix astra-web run build` | 无 |

本地前后端分离热重载调试：先拉起 [Compose](../docker-compose.yml)，再在两个终端分别运行 `mvn -pl astra-server spring-boot:run` 与 `npm --prefix astra-web run dev`（[Vite 配置](../astra-web/vite.config.js)默认将 `/api/v1` 代理至 `http://127.0.0.1:8080`，可用 `ASTRA_API_TARGET` 覆盖）。

全量回归需 [Compose](../docker-compose.yml) 中的 openGauss A 模式、Redis 和 ES7 就绪。测试会建删临时 schema 和索引，使用隔离实例。数据库和 ES 测试地址可用 `ASTRA_DB_IT_URL`、`ASTRA_DB_IT_USER`、`ASTRA_DB_IT_PASSWORD` 和 `ASTRA_ES7_IT_URL` 覆盖。

```sh
mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test
git diff --check
```

核对各模块本轮 `target/surefire-reports/TEST-*.xml`。要求无编译警告、失败、错误或意外跳过。定向运行跨模块用例可加 `-Dtest=类名 -Dsurefire.failIfNoSpecifiedTests=false`，须确认目标类实际执行。真实外网验收 `DeepSeekAcceptance` 需单独指定，仅获授权后在本机测试库和索引运行，受 `ASTRA_DEEPSEEK_LIVE` 与 `SPRING_AI_OPENAI_CHAT_API_KEY` 控制。部署改动另验[单 JAR 与 Helm](../deploy/helm/README.md)。

## 如何新增工具

1. 在 `astra-extend` 的业务包实现 [AstraPlugin](../astra-spi/src/main/java/com/company/hrms/astra/spi/plugin/AstraPlugin.java)。参照 `RecruitResumePlugin` 的查询或 `HrWriteTools` 的写入。声明唯一插件 ID、版本和工具名。代码工具避开声明式前缀 `ext_hr_` 和内核保留名 `tool_describe`、`skill_load`。组合 `ToolSchema`、`ToolMeta` 和处理器。入参用对象 Schema，限制额外字段和长度，引用仅限本地 `#`。身份来自 `ToolInvocation.actor()`。
2. 在业务自动配置中暴露插件 Bean。新增自动配置类需登记到 [AutoConfiguration.imports](../astra-extend/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports)。核对 `RevisionTools` 的来源、修订和策略摘要。升级前验证旧快照仍能解析，不用同名新实现替换锁定版本。
3. 声明角色、敏感级别、数据范围和[副作用类型](agnes-java-spec.md#5-工具执行与恢复)。标准外写需要 `HrmsGateway.WriteOperation`、范围检查、幂等回执及查单支持。缺少查单映射时结果未知将进入对账。只给模型返回裁剪后的摘要，外部文本标为 `UNTRUSTED`。
4. 在管理后台核对插件及工具，先配外写审批兜底，再绑定场景、预览和发布。用最小权限账号测试新回合、旧回合恢复、参数错误、越权无副作用及脱敏。需要 MCP 时再开启场景暴露，验证列举、调用、撤销、审计和本人轮询。
5. 对已有 HRMS HTTP 路由，参照 `AdminToolController` 和 `DeclarativeHttpToolExecutor` 检查声明式配置及响应投影。试调可见的只读 GET 时，允许路径内会真实发出请求，路径外拒绝。POST 只离线渲染。标准网关见 [HTTP 契约](hrms-http-integration.md)。

## 编码约定

- **依赖**按[模块边界](agnes-java-spec.md#1-模块边界)单向引用，版本由 [父 POM](../pom.xml) 管理。协议、SPI、账本、内核不得引入 Spring、数据库驱动、MyBatis、Redis、ES 或 MCP SDK。业务解析库留在扩展层。
- **结构**按 `com.company.hrms.astra.<领域>` 分包，不卡机械的单文件/单方法行数上限，但须分开权限、状态转换、持久化和外部调用，避免职责混杂的上帝类。Java 17 不可变载荷/快照优先用 `record`、枚举或密封类型；普通组件、可变实体或日志/构造器样板**允许按需合理使用 Lombok**（编译期 `optional`/`provided` 依赖）。参数多时用命令对象。用卫语句和具名方法，避免超过三层嵌套、嵌套三元和复杂 Stream。协议值与阈值用具名常量。
- **命名与注释**沿用 `sessionKey`、`turn`、`step`、`rlzyId`，JSON 和 SQL 中人员标识用 `rlzy_id`。公开类型写中文 Javadoc，说明职责与线程安全性。状态跃迁、摘要、事务和安全检查注明保护的不变量。
- **错误与日志**业务拒绝用 `AstraException` 和 [ErrorCode](../astra-protocol/src/main/java/com/company/hrms/astra/protocol/ErrorCode.java)，转换异常保留原因，不吞异常。按上下文带 `sessionKey`、`rlzyId`、`traceId`。日志及对外错误不得携带凭据、请求原文、工资、银行卡号、手机号、证件号或文件正文。
- **模型与检索**工具必须经内核执行。禁用 `@Tool` 自动执行、`ToolCallingManager.executeToolCalls()`、`ChatMemory` 和 `QuestionAnswerAdvisor`。ES7 沿用 Spring Data Template，禁止使用 `ElasticsearchVectorStore`、ES8 顶层 `knn` 或假向量。TLS 校验例外仅限内网模型专属客户端。
- **数据层**使用 MyBatis `@Mapper` 接口和独立 XML，多参数显式 `@Param`，SQL 关键字大写，值用 `#{...}` 绑定。禁止拼接外部输入、在 Java 中写业务 SQL、物理外键和数据库级联。A 模式空串视作 NULL，禁止用空串作等值判断。纯日期用 `VARCHAR(10)`，JSON 和列表用 TEXT 与 TypeHandler。禁用 `ON CONFLICT`、`MATERIALIZED`、`SKIP LOCKED`、PG 数组及 SQL 层 JSON 运算符。不引入 Flyway、PostgreSQL 驱动或数据库通知。
- **前端**沿用 Vue 3、纯 JavaScript、`<script setup>` 和原生 CSS，**禁止引入 TypeScript、Element Plus 等重型第三方 UI 组件库**以降低企业内网 npm 依赖门槛。复杂状态抽到 composable，页面拆成单一职责组件。用户文字按文本显示，助手 Markdown 与图表走既有安全处理，解锁明细不落浏览器存储。
- **测试**Java 用 JUnit 5 与 AssertJ，前端用 `node --test`。测试名写明条件和可观察结果。除成功路径外，按风险覆盖篡改、拒绝、重复、超时与恢复。禁止占位实现、硬编码假成功或为通过测试放宽校验。

## 配置边界

- [本地](../astra-server/src/main/resources/application-local.yml)与[内网](../astra-server/src/main/resources/application-intranet.yml)均继承[公共配置](../astra-server/src/main/resources/application.yml)。覆盖项见 [.env.example](../.env.example)，不要整份导出本地变量覆盖内网设置。JDBC 坐标可由 `gaussdb.jdbc.groupId` 和 `gaussdb.jdbc.version` 构建属性覆盖。
- 纯内网设置 `ASTRA_LLM_DEFAULT_PROVIDER=intranet`、`ASTRA_LLM_INTRANET_ENABLED=true`、`ASTRA_LLM_DEEPSEEK_ENABLED=false`。经授权的环境注入 `XZ_LLM_BASE_URL`、`XZ_LLM_ACCESS_CODE`、`XZ_LLM_BIZ_SCENARIO` 等实际配置。核对系统号、模型和证书。修改网关契约前须取得授权手册 `docs/内网模型接口协议.md`，仅本地查阅，禁止提交或转发。
- 联调真实系统前关闭开发身份切换，替换管理员示例和 `ASTRA_DETAILS_AES_KEY`，限制服务直连。多副本共用明细密钥、账本、通知频道和支持文件锁的工作区。
