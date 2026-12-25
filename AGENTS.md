# HRMS Astra 项目索引

Astra 是面向 HR 和招聘的受控 Agent 运行时。Web 工作台提供对话、审批、文件、轨迹和管理后台，外部客户端可按场景调用 MCP。模型提出工具调用，内核决定权限、审批、执行与恢复。会话账本记录执行事实。

## 按任务阅读

先看[当前进度](docs/PROGRESS.md)，再按任务选读。**以本次检出的源码、配置、SQL 和测试为准**。文档与实现不符时指出差异，不据旧文档改变行为。

| 任务 | 入口 |
| --- | --- |
| 了解功能、启动工作台 | [README](README.md) |
| 开发、测试、交付 | [开发指南](docs/DEVELOPER.md) |
| 独立审查、复验 | [审核指南](docs/REVIEWER.md) |
| 查模块、状态机、数据和接口 | [架构设计](docs/agnes-java-spec.md) |
| 接入或部署 | [HRMS HTTP](docs/hrms-http-integration.md) · [Helm](deploy/helm/README.md) · [环境变量](.env.example) |
| 对照界面 | [静态原型](docs/astra-ui/README.md)，生产行为看 [astra-web/src](astra-web/src) |

## 代码入口

- 对话从 `astra-server` 的 `ConversationController` 进入，经 `SessionRunner` 驱动 `astra-core`。事件归约在 `astra-ledger`，持久化与通知在 `astra-store-db`。
- 业务工具在 `astra-extend` 的 `hr`、`recruit`、`workspace` 包。模型适配、制度检索、MCP 分别在 `astra-model-springai`、`astra-search-es7`、`astra-mcp`。
- 场景对应 `agentId`，会话对应 `sessionKey`，人员统一用 `rlzyId`（对外 `rlzy_id`、请求头 `X-Rlzy-Id`），禁止混用 `empId`、`userId`、`staffNo`。

## 不可违背的架构红线

- **模块边界**：`astra-protocol`、`astra-spi`、`astra-ledger`、`astra-core` 不得引入 Spring、MyBatis、数据库驱动、Redis、ES 或 MCP SDK；业务解析库留在 `astra-extend`。
- **模型与检索**：所有工具经内核执行，禁用 Spring AI `@Tool` 自动执行、`ToolCallingManager.executeToolCalls()`、`ChatMemory`、`QuestionAnswerAdvisor`；ES7 沿用 `ElasticsearchOperations`，禁用 `ElasticsearchVectorStore`、ES8 顶层 `knn` 与假向量。TLS 校验例外仅限内网模型专属 `HttpClient`。
- **数据层**：全库零物理外键（禁 `REFERENCES` / `FOREIGN KEY` / `ON DELETE CASCADE`），不引入 Flyway、PostgreSQL 驱动或数据库通知；遵守 GaussDB A 模式（禁 `''` 空串等值判断、`ON CONFLICT`、`SKIP LOCKED`、`MATERIALIZED` 与 SQL JSON 运算符），SQL 留在 MyBatis XML 并强制 `#{...}` 绑定。
- **核心不变量**：`Reducer` 无 IO、不原地改旧状态；保护会话归属、L4 工资明细零进模型/日志/浏览器存储、回合修订与模型快照锁定、外写审批与未知结果防重围栏。
- **前端约束**：`astra-web` 保持极简少依赖（Vue 3 + 纯 JS + 原生 CSS），禁止引入 TypeScript、Element Plus 等重型第三方 UI 组件库。
- **敏感隔离**：不要提交 `.env`、凭据或本地私有协议 `docs/内网模型接口协议.md`。

## 停下来询问人类与协作边界

- 遇到以下情况先停下说明对比与影响，请负责人拍板后再改：存在成熟第三方框架需决定**引入框架还是自研**；新增重型依赖或中间件；变更表结构、状态机或对外接口契约；涉及真实内网地址或凭据。
- **协作分工**：开发任务须同步回归测试、文档与[进度](docs/PROGRESS.md)；独立审查默认只审不改，审查通过后由审阅者留存本地提交基线，不推送远端。
