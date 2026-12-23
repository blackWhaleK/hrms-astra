# HRMS Astra — 企业级受控 HR Agent 运行时

> **核心设计心智**：大模型只负责“理解意图与提议工具调用”；**Astra 内核**负责“身份识别（`rlzy_id`）、回合级版本与模型快照锁定、行级/列级数据权限裁剪、审批组拦截、幂等调用与防重单围栏、RFC 8785 JCS + SHA-256 哈希链记账与故障恢复”。

---

## 1. 项目概览与模块架构

HRMS Astra 是一套面向企业内部人事场景的受控智能工作台，支持**独立工作台门户**与 **HRMS `?rlzy_id=...&embed=1` iframe 嵌入**双模式运行，内置 7 个插件共 31 个工具（12 个 HR 与招聘查询、5 个受控业务写入、14 个工作区与通用工具）、管理后台（场景编排与提示词与版本发布回滚、声明式 HTTP 工具工厂、Skill 库、审批组路由、制度重索引、异常对账）以及单步分段 Prompt Diff 的 Trace 审计台。

### 1.1 四层单向依赖模块结构

| 层级 | 模块 | 职责说明 |
| --- | --- | --- |
| **L4 门面与交付层** | `astra-web`<br>`astra-server`<br>`astra-mcp`<br>`deploy/helm` | Vue 3 极简工作台（纯 JS + 原生 CSS，零重型第三方 UI 库）；Spring Boot `3.5.9` REST/SSE 服务、无状态 MCP 场景端点（`POST /mcp/{agentId}`）、Actuator 独立管理端口（`8081`）与 90 天保留期清理；K8s Helm Chart |
| **L3 基础设施与业务适配层** | `astra-store-db`<br>`astra-model-springai`<br>`astra-search-es7`<br>`astra-extend` | GaussDB 505 / openGauss 5.1（`A` 模式、全库零物理外键、原生 MyBatis XML）账本存储与 Redis `6.2.20` 跨副本通知；OpenAI/DeepSeek 与公司内 `xzAiGateway` 多模型路由适配器；ES 7.x `bm25`（免向量）/`hybrid` 制度检索；工作区 `workspace`、招聘扩展 `recruit`、HR 工具集与 `MockHrmsGateway` / `HttpHrmsGateway` |
| **L2 纯 Java 内核管控层** | `astra-spi`<br>`astra-core`<br>`astra-loop-default` | 插件/工具/模型/网关 SPI；`InboxManager`、`ToolGate`、副作用三明治（`EffectRuntime`）、`UncertainEffectFence` 未知结果围栏、L4 工资条机密隔离、回合级版本与模型档位锁定（零 Spring/DB 依赖） |
| **L1 协议与账本基座层** | `astra-protocol`<br>`astra-ledger`<br>`astra-testkit` | 核心领域 `record`、RFC 8785 JCS 规范化、`SHA-256` 哈希链、`AES-256-GCM` 加解密；无副作用纯函数 `Reducer` 与 Timeline / Trace 投影；纯内存端到端测试套件 |

### 1.2 核心文档导航

- [系统架构与业务规格说明书 v1.6](docs/agnes-java-spec.md)
- 《智能平台大模型应用服务接入手册 V1.6》为公司私有协议，公开版本不附带原文。获取方式见本文第 3.3 节。
- [MCP 工具开发实战（Java 插件、HTTP 工具、授权调用与审批回执）](docs/mcp-tool-guide.md)
- [外部业务系统 iframe 嵌入接入指南（URL 契约、组件示例、SSO 防篡改与 Nginx 配置）](docs/iframe-integration-guide.md)
- [自研 HRMS HTTP 接口对接与验收契约](docs/hrms-http-integration.md)
- [项目通俗学习指南](docs/LEARNING_GUIDE.md)
- [开发规范与架构红线](AGENTS.md) ｜ [独立审查手册](docs/REVIEWER.md) ｜ [研发里程碑看板](docs/PROGRESS.md)
- [Kubernetes Helm 部署说明](deploy/helm/README.md)

---

## 2. 本地开发环境快速启动（`local` Profile）

1. **前置依赖**：JDK `17+`、Maven `3.9+`、Node.js `^20.19.0 || >=22.12.0`、Docker / OrbStack。
2. **拉起本地容器**（openGauss `5.1.0` `A` 模式 + Redis `6.2.20` + Elasticsearch `7.17.24`）：
   ```bash
   docker compose up -d
   ```
3. **运行全量测试与前端构建打包**：
   ```bash
   # 前端单测与生产构建
   npm --prefix astra-web ci
   npm --prefix astra-web test
   npm --prefix astra-web run build

   # 后端全量单元与真库集成测试
   mvn -B -ntp -Dmaven.compiler.failOnWarning=true clean test

   # 打包内嵌前端静态资源的单可执行 JAR
   mvn -B -ntp -Pweb -DskipTests package
   ```
4. **启动本地服务**：
   ```bash
   java -jar astra-server/target/astra-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
   ```
   浏览器访问 `http://localhost:8080`（业务端口 `8080`，Actuator 健康检查端口 `8081`：`http://localhost:8081/actuator/health/readiness`）。

---

### 2.1 场景、招聘与 MCP（v1.6）

预置员工自助场景（`hr-self-service`）、部门经理场景（`hr-manager-copilot`）、HRBP 专员场景（`hr-bp-workbench`）和招聘管理场景（`recruit-talent`）。已有自定义名称保持不变。场景编排继续使用 `/api/v1/admin/agents`，Web 新回合锁定当时的场景修订和模型。

`astra-extend` 的 `recruit.resume` 插件提供只读工具 `recruit_recent_resumes`。参数为 `{}` 或 `{"keyword":"Java"}`。上海日期从今天往前 30 天到今天，两端均含。经理可查本部门，HRBP 可查分管部门，管理员可查全部，手机号统一掩码。两个 Profile 的 `ASTRA_RECRUIT_MODE` 均默认 `mock`，数据在内存中生成。切换 `http` 时按 [.env.example](.env.example) 配置地址、白名单和超时，可选的 `RECRUIT_SERVICE_TOKEN` 由环境或 Secret 注入。

- MCP 服务版本 `1.6.0`。通过可信网关注入 `X-Rlzy-Id`，连接 `POST /mcp/{agentId}`。例如招聘客户端使用 `POST /mcp/recruit-talent`。前缀由 `ASTRA_MCP_ENDPOINT` 配置。
- 管理员用 `GET /api/v1/admin/mcp/scenes` 查看完整场景，再用 `PUT /api/v1/admin/mcp/scenes/{agentId}/exposure` 提交 `{"enabled":true}` 或 `{"enabled":false}`。开关存入 `mcp_scene_exposures`，默认关闭。开启前须启用并发布场景，生效版本不得绑定 `LOCAL` 或 `INTERACTIVE` 工具，全部 `OUTWARD` 工具须具备审批兜底。每次调用按当前版本、插件状态、角色及数据范围校验。
- 用 `GET /api/v1/admin/mcp/audits?agentId=recruit-talent` 核对脱敏审计。写操作收到 `PENDING_APPROVAL` 后，申请人回到原场景端点调用 `astra_approval_status_get`。详见 [MCP 实战](docs/mcp-tool-guide.md)。
- **从 v1.4 升级**请先停旧副本并备份。幂等升级脚本会清理旧工具开关，历史审计归入 `astra.mcp`。升级后按场景重新核准授权，见 [部署说明](deploy/helm/README.md)。

### 2.2 使用个人工作区（v1.6）

1. 独立门户和 `?embed=1` 的页头都有“我的文件”。在这里查看配额、浏览目录、上传、下载和软删除。点击输入框左下角的“＋”可从本机上传，也可从“我的文件”选择已有文件。移除附件标签只取消本次引用。附件消息仅携带本人沙箱内的相对路径，服务端核验后附加文件摘要。
2. 要让模型分析文件或生成报告，管理员在“场景编排”按需绑定 `workspace.files` 与 `workspace.common` 的工具并发布。新回合生效。例如上传一份测试表格，要求“先确认统计口径，再按部门汇总，画柱状图并交付 Markdown 报告”。
3. 任务进度在输入框上方更新，结束后可展开回看。出现“等待你确认”时，可在卡片上选择、补充或跳过，也可直接发送文字。两种入口都回答当前问题并唤醒原回合。“等待审批”期间仍能排队下一问。
4. 图表可下载 PNG，表格支持排序和过滤。只有 `file_present` 会生成交付物卡片。点击“在线预览”调用 `GET /api/v1/files/preview`，支持 Markdown、按工作表切换的 XLSX、单表 CSV（`sheet=CSV` 按逻辑记录分页）及 TXT、JSON、DOCX、PDF 分页。用户消息始终为纯文本。助手消息与 Markdown 预览转义原始 HTML，链接仅允许 HTTP、HTTPS 和 mailto。

**文件隐私与保留期**　上传前请确认文件可交给所选模型处理。`file_read` 和 `file_search` 的结果可进入模型和会话账本，正文不做正则脱敏。应用日志、审计日志和错误响应不得包含文件正文。默认每人 1 GiB，上传单文件 20 MiB，工具单次写入 10 MiB。有效文件按最后修改时间保留 90 天，软删除后保留 7 天。

整次上传请求默认上限为 25 MiB。Tomcat 在拒绝超限请求后最多再读取并丢弃 32 MiB，以便客户端收到结构化 413 响应。调大 `ASTRA_WORKSPACE_MAX_REQUEST` 时，请同步评估 `SERVER_TOMCAT_MAX_SWALLOW_SIZE`，为超限请求留出余量。

本地目录默认为 `./data/workspace`，内网默认为 `/mnt/sfs/astra-workspace`。多副本共用同一个 SFS 读写卷。详见 [环境变量](.env.example) 和 [Helm 挂载说明](deploy/helm/README.md#工作区与华为-sfs)。

### 2.3 在对话中查看执行轨迹

在独立门户选择场景并发送首条消息，或从“最近会话”和“搜索会话”打开本人会话。点击顶栏“我的文件”左侧的“轨迹”，可在同一会话的 `#/chat?session=<sessionKey>` 与 `#/trace?session=<sessionKey>` 之间切换。直接打开 `#/trace` 时可从侧栏或搜索选择会话。新对话首屏和 `?embed=1` 隐藏切换器，嵌入页的轨迹链接回到对话页。

- 展开“运行模式”可查看循环、各轮锁定的场景修订与模型、完整性状态、链头 SHA-256 及逐事件摘要。场景名称按场景 ID 匹配当前可见目录，缺失时显示 ID。点击“刷新轨迹”重新读取快照。哈希链或请求快照校验失败时，时间轴、事件明细与抽屉全部锁定。记录服务端返回的故障序号，在问题修复后点击“重新校验”。
- 输入、模型、工具共用活跃时间轴，排除两轮间的空闲和审批、本人提问的挂起等待。点输入标记定位轮次，点橙条查看工具摘要及副作用、决策记录。筛选和搜索只改变明细与匹配条数，保留整轮耗时。一次请求、工具调用或决策的关联事件各合并为一行。
- 点击蓝条或助手行，查看“提示词”“工具”“消息”“Token”“对比”。消息按该步压缩边界展示，受保护明细只保留占位。对比默认选上一次推理，也可改选同会话其他步骤，查看分段提示词和工具 Schema 差异。

## 3. 公司内网实机联调准备清单与操作手册（`intranet` Profile）

工程已内置 `application-intranet.yml`，支持通过 `--spring.profiles.active=intranet`（或环境变量 `SPRING_PROFILES_ACTIVE=intranet`）一键切换内网配置。进入公司内网环境联调前，请按以下 **5 项清单**逐一准备与核对：

### 3.1 构建环境与公司内私服准备（离线 / 私服编译）

1. **安装构建工具**：确认内网编译机具备 **JDK 17**、**Maven 3.9+** 与 **Node.js（`>=20.19` 或 `>=22.12`）**。
   - 若内网服务器无 Node.js，也可先在开发机执行 `npm --prefix astra-web run build`，将生成的 `astra-web/dist`（完整目录，含按需加载的图表资源）随包带入内网，或直接在开发机打好单可执行 JAR 带入。
2. **配置 Maven / npm 内网私服**：
   - 将 Maven `settings.xml` `<mirror>` 指向公司内 Nexus / Artifactory 私服；`npm config set registry <公司内npm镜像地址>`（前端采用 Vue 3、Vite 与 Vue 插件，`marked` 和 `echarts/core` 随包构建，无外网 CDN 依赖）。
3. **GaussDB JDBC 驱动坐标一键切换**：
   - `pom.xml` 默认声明公网可用的 `com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058`；
   - 若公司内私服托管的是华为企业内部版驱动（例如 `com.huawei.gaussdb:gaussdbjdbc:505.2.1.SPC0800`），**无需修改 `pom.xml`**，打包时直接附加 `-D` 参数覆盖即可：
     ```bash
     npm --prefix astra-web ci && npm --prefix astra-web run build
     mvn -B -ntp -Pweb -DskipTests \
       -Dgaussdb.jdbc.groupId=com.huawei.gaussdb \
       -Dgaussdb.jdbc.version=505.2.1.SPC0800 \
       package
     ```

### 3.2 内网三大基础设施连通性与权限核对

`application-intranet.yml` 已预置公司内测试环境默认地址（均支持环境变量覆盖），落地前请确认网络策略（防火墙/安全组）已放通联调机到以下中间件的端口：

| 中间件 | 预置内网默认配置（环境变量可覆盖） | 联调前必查事项 |
| --- | --- | --- |
| **GaussDB 505** | `xxx.x.x.xx:8000/hrmsdb`<br>用户：`dbuser`（`DB_URL` / `DB_USER` / `DB_PASSWORD`） | 1. 确认目标库为 **`A` 兼容模式**（Oracle 兼容模式）；<br>2. **建表方式二选一**：<br>　• 若 `dbuser` 账号有建表权限：保持 `ASTRA_DB_INIT_SCHEMA=true`，启动自动幂等建表（全库 **0 物理外键**）；<br>　• 若须由 DBA 预建表：请 DBA 在目标 schema 依次执行 `astra-store-db/src/main/resources/schema/` 下的 `upgrade-mcp-v1.4-to-v1.5.sql`、`astra-schema.sql`（23 张核心表）与 `mock-hrms-schema.sql`（8 张 Mock 演示表，仅 `mock` 模式需要），启动时设 `ASTRA_DB_INIT_SCHEMA=false`。 |
| **Redis 6.2.20** | `xxx.x.x.xx:6379`，**`database: 11`**<br>前缀：`hrms:astra:notify`（`REDIS_HOST` / `REDIS_DB` / `REDIS_PASSWORD`） | 1. 确认密码与 `11` 号库可正常 `AUTH` + `SELECT 11`；<br>2. 确认未禁用 `PUBLISH` / `SUBSCRIBE` 命令（用于多副本 SSE 流与审批唤醒）；<br>3. 若多人共用同一 Redis 实例独立调测，建议各自覆盖不同的 `ASTRA_REDIS_CHANNEL_PREFIX`。 |
| **Elasticsearch 7.x** | `http://xxx.x.x.xx:9200`<br>用户：`elastic`（`ES7_URIS` / `ES7_USERNAME` / `ES7_PASSWORD`） | 1. 默认已启用 **`ASTRA_ES7_RETRIEVAL_MODE=bm25`**，**无需任何外部 Embedding 向量服务**即可完成制度入库、重索引与检索；<br>2. 确认 `elastic`（或分配的业务账号）对 `astra_policy_chunks*` 索引及别名拥有创建与读写权限（客户端已内置 `compatible-with=7` 协议头并自动按 `ik_max_word -> smartcn -> standard` 降级探测分词器）。 |

### 3.3 公司内智能平台大模型网关（`xzAiGateway`）参数准备（核心必办）

本地构建和测试无需协议原文。了解网关适配设计可查阅[架构规格](docs/agnes-java-spec.md)第 4.2 节。

修改网关契约或开展内网联调前，请通过公司内部渠道向项目负责人申请《智能平台大模型应用服务接入手册 V1.6》。获授权后将协议保存在本地 `docs/内网模型接口协议.md`。Git 已忽略该路径，请勿提交或公开转发原文。

联调时请对照手册，向**企业应用集成平台**申请或确认以下参数（通过环境变量覆盖 `application-intranet.yml` 中的 `FILL_IN_*` 占位）：

1. **3 项必填接入凭证（缺一不可）**：
   - `XZ_LLM_BASE_URL`：公司内智能网关真实地址（如 `https://xx.xx.xx.xx:port`，默认拼接路径 `/xzgateway/api/v1/chat`）；
   - `XZ_LLM_ACCESS_CODE`：平台分配的授权访问码（适配器自动注入 `Authorization: Bearer <AccessCode>` 且对异常与日志全脱敏）；
   - `XZ_LLM_BIZ_SCENARIO`：已报备的业务场景标识（对应公共头 `bizScenario`）。
2. **5 项需与网关侧核对一致的协议参数**：
   - **系统编码**：`XZ_LLM_REQ_SYS_ID` 与 `XZ_LLM_SOUR_SYS_ID`（当前默认 `Z00375`，请确认与公司内集成平台登记的 HRMS 系统编号一致）；
   - **服务码与模型号**：`XZ_LLM_SERV_ID`（默认 `1001`）、`XZ_LLM_MODEL` 与 `XZ_LLM_SUB_SERV_ID`（当前默认 `DeepSeek_32B_Dense_SFT_A100`，请确认网关实际发布的模型标识，且**该模型后端支持工具调用 `tools` / `tool_calls`**）；
   - **HTTPS 证书校验**：`application-intranet.yml` 默认 `XZ_LLM_SSL_SKIP_VERIFY=true`（仅跳过公司内网关专属 `HttpClient` 的自签/内网 CA 证书校验，不影响其他 HTTPS 客户端）；若已将公司内根证书导入 JRE `cacerts`，可设为 `false`；
   - **工具结果消息格式兼容**：默认 `XZ_LLM_TOOL_MESSAGE_MODE=openai_tool`（标准 `role=tool`）；若实测公司内网关模型对 `tool` 角色或 `user/assistant` 奇偶交替有严格校验报错，直接注入 `XZ_LLM_TOOL_MESSAGE_MODE=user_envelope` 即可平滑规整；
   - **关闭外网 DeepSeek 档位（纯内网必设）**：内网不通公网时，请设置 **`ASTRA_LLM_DEEPSEEK_ENABLED=false`** 且 **`ASTRA_LLM_DEFAULT_PROVIDER=intranet`**（前端检测到仅启用 1 个模型时会自动隐藏模型切换按钮，避免用户误切外网报错；若在可通双网的测试区验证双模型热切，则保持两者均为 `true`）。

> **说明**：公司内协议要求的 `userId`（固定取当前会话员工 `rlzyId`）、上海时区 `reqDate`（`yyyyMMdd`）、`reqTime`（`HH:mm:ss.SSS`）以及当日唯一流水号 `reqSeqNo` / `globSeqNo` 均由 `XzGatewayModelAdapter` 动态生成，无需人工配置。

### 3.4 自研 HRMS 系统对接准备（建议分两阶段推进）

- **阶段 A — 先用 `mock` 模式打通“内网三件套 + 公司内大模型网关”闭环（推荐首日优先）**：
  - 保持默认 `ASTRA_HRMS_MODE=mock`、`ASTRA_DEV_SWITCHER=true`；
  - 启动后系统自动灌入 6 个部门、35 名模拟员工、预置审批组规则及 8 篇 HR 制度切片，零外部业务系统依赖即可完整验证公司内模型工具调用、BM25 制度检索、L4 工资条加密隔离与请假审批续跑。
- **阶段 B — 切换 `http` 模式对接真实自研 HRMS 与 iframe 嵌入**：
  1. **HRMS 侧接口准备**：按 [HRMS HTTP 对接契约](docs/hrms-http-integration.md) 暴露或适配 6 个内部端点（`/identity`、`/subordinates`、`/hrbp-scope`、`/read`、`/write`、`/receipts`），确保识别 `X-Rlzy-Id` / `rlzy_id`、写操作按 `Idempotency-Key` 幂等落单，且明确未落单的业务拒绝返回 `{"code":"E_RELATION","effect":"none"}`；
  2. **切换运行时参数**：设置 `ASTRA_HRMS_MODE=http`、`HRMS_API_BASE_URL=http://<真实HRMS内网地址>`、`HRMS_ALLOWED_HOSTS=<真实HRMS域名或IP>`、`HRMS_SERVICE_TOKEN=<服务鉴权Token>`，并将开发身份切换器关闭（`ASTRA_DEV_SWITCHER=false`）；
  3. **安全密钥与管理员配置**：用 `openssl rand -base64 32` 生成正式 32 字节密钥注入 `ASTRA_DETAILS_AES_KEY`（多副本必须共享同一密钥），并将 `ASTRA_ADMIN_IDS` 设为真实管理员的 `rlzy_id`（逗号分隔）；
  4. **HRMS 及其他业务系统前端 iframe 嵌入与反向代理配置**：嵌入地址为 `http://<astra域名或IP>:8080/?embed=1&rlzy_id=<当前登录员工号>#/chat`；若前置 Nginx / Ingress，务必放行宿主域名 `frame-ancestors` 并对 `/api/v1/` 下的 SSE 流路径配置 **`proxy_buffering off;`** 与 **`proxy_read_timeout 3600s;`**，完整接入示例与排障见 [外部业务系统 iframe 嵌入接入指南](docs/iframe-integration-guide.md)。

### 3.5 内网实机一键启动模板与现场冒烟验收步骤

#### （1）纯内网环境启动脚本模板

```bash
export SPRING_PROFILES_ACTIVE=intranet

# 1. 公司内智能网关必填三项（联调现场填入真实值）
export XZ_LLM_BASE_URL="https://<公司内网关真实域名或IP>"
export XZ_LLM_ACCESS_CODE="<集成平台分配的AccessCode>"
export XZ_LLM_BIZ_SCENARIO="<已报备的业务场景码>"

# 2. 按需核对公司内网关系统号与模型号（与默认一致可省略）
export XZ_LLM_REQ_SYS_ID="Z00375"
export XZ_LLM_SOUR_SYS_ID="Z00375"
export XZ_LLM_MODEL="DeepSeek_32B_Dense_SFT_A100"
export XZ_LLM_SUB_SERV_ID="DeepSeek_32B_Dense_SFT_A100"

# 3. 纯内网无公网出口时关闭外网 DeepSeek 档位
export ASTRA_LLM_DEFAULT_PROVIDER=intranet
export ASTRA_LLM_DEEPSEEK_ENABLED=false
export ASTRA_LLM_INTRANET_ENABLED=true

# 4. 启动单可执行 JAR（中间件地址若与 application-intranet.yml 默认值不同，按需 export DB_URL / REDIS_* / ES7_*）
java -jar astra-server-0.1.0-SNAPSHOT.jar
```

#### （2）现场 6 步冒烟验收清单

1. **探针就绪检查**：访问 `curl http://localhost:8081/actuator/health/readiness`，确认返回 `{"status":"UP"}`（代表 GaussDB 连接与启动审批覆盖自检通过）。
2. **门户与身份检查**：浏览器打开 `http://localhost:8080`，确认页面正常加载，`GET /api/v1/me` 返回当前 `rlzy_id`、可用场景 与已启用模型档位（只有一个档位时输入区自动隐藏模型切换器；双模型开启时可一键切换）。
3. **ES7 免向量制度检索验收**：新建“员工自助场景”会话，提问 *“年假怎么休？未休完怎么处理？”*，确认触发 `hr_policy_search`（BM25 模式）并在回复下方可点开制度原文出处抽屉。
4. **L4 薪酬机密零进模型验收**：提问 *“查一下我上个月的工资条”*，确认对话流出现加密工资卡、本人点击“解锁明细”可查看金额，且进入 **Trace 视图**核对发往公司内大模型的 `tool/result` 文本中**不含任何具体薪资数字**。
5. **受控写操作与 Redis 跨副本唤醒验收**：提问 *“帮我申请明天请 1 天年假，去医院体检”*，确认会话进入 `等待审批（PARKED）` 并生成审批卡；切换至审批人身份在“审批中心”点击同意，确认会话经 Redis Pub/Sub 自动唤醒并沿原回合锁定的配置与模型完成落单回复。
6. **哈希链与费用日报验收**：在 **Trace 视图**确认会话完整性状态为 `VERIFIED`、单步推理展示实际调用的 `intranet` 档位与模型号；切换管理员（默认 `RL000001`）进入“管理后台 -> 用量与审计”，确认当日 Token 消耗已按真实模型号准确归集。
