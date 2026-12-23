# HRMS Astra 项目通俗学习指南（轻松读懂版）

这份文档去掉了晦涩的技术黑话，用**大白话 + 流程图 + 真实业务场景**，带你快速看懂这个项目有哪些功能、代码是怎么跑起来的。

---

想亲手做一个外部 Agent 能调用的工具？从 [MCP 工具开发实战](mcp-tool-guide.md) 的“查询我的部门”开始。

## 1. 一句话看懂：这个项目是干嘛的？

这是一个**给公司内部用的人事与招聘工作台**（员工可以在网页上跟它聊天：查考勤、查制度、看工资条、提请假、办补卡）。

但它和普通的 AI 聊天框有一个本质区别：

> **在这里，大模型（AI）只是一个“没有实权的传话秘书”，Astra 代码内核才是“管印章的 HR 柜台”。**

- **AI 只能动嘴**：理解员工说了啥，然后向系统**申请**：“我想调用请假接口”。
- **我们的代码负责把关**：
  1. **查身份**：你是谁？普通员工只能查自己，经理才能查下属。
  2. **防泄密**：查工资条时，真实金额直接加密传给员工网页，**连 AI 自己都看不到一分钱数字**。
  3. **卡审批**：向业务系统写入数据（比如请假、补卡）时，必须先停下来，等领导在网页上点“同意”才真正执行。
  4. **防重单**：网络卡顿超时了，绝不糊里糊涂再发一次请求，防止给员工重复请两次假。
  5. **防抵赖**：每一步操作都像银行流水一样串成防伪链条存进数据库，谁改一个字系统立刻报警。

---

## 2. 系统里有哪些功能？（页面上能干啥）

独立门户（`astra-web`）提供以下四项功能。

| 功能 | 给谁用的 | 能干什么事 |
| --- | --- | --- |
| **① 智能对话页** | 全体员工 | 选择场景后跟 AI 聊天办事；看引用的公司制度原文；点击安全卡解锁自己的工资条；正在回答时还能中途插话（`STEER`） |
| **② 审批中心** | 领导 / HR | 实时收到下属通过 AI 提交的请假、补卡等申请，点“同意”或“驳回” |
| **③ 会话轨迹（Trace）** | 会话本人 | 在会话顶栏点“轨迹”，从输入、模型、工具三条泳道定位步骤。蓝条可查提示词、工具、消息、Token 和跨步对比，橙条可查工具摘要。活跃耗时已扣除挂起和轮间空闲。嵌入页隐藏轨迹入口 |
| **④ 管理后台** | 系统管理员 | 不用改代码重启，在“场景编排”发布提示词和工具版本、按场景授权 MCP、开关插件、配置新的 HTTP 接口工具、上传公司制度文档、设审批规则、看费用报表 |

### `astra-extend` 提供的 31 个工具

- **12 个“只看不改”的查询工具**（直接查，不用审批）：
  - **查制度**：搜公司考勤、薪酬、休假规定（`hr_policy_search`）
  - **查人员**：查本人档案、查组织架构、经理搜下属、看下属脱敏档案、HR 看部门人数
  - **查出勤**：查假期余额、休假记录、打卡异常记录、经理看团队今日出勤汇总
  - **查工资**：查本人月度工资条（`hr_payslip`，最高保密级别 **L4**）
  - **查简历**：招聘管理场景（`recruit-talent`）绑定 `recruit.resume` 的 `recruit_recent_resumes`。传 `{}` 或仅传 `keyword`，按上海日期取今天及此前 30 天的投递。经理看本部门，HRBP 看分管部门，管理员看全部，手机号已掩码。扩展包 `recruit` 默认使用纯内存 Mock，也可独立切换 HTTP 网关。
- **5 个“会改数据”的申请工具**（全部需要领导审批）：
  - 请假（`hr_leave_apply`）、补卡（`hr_attendance_correction_apply`）、改手机号（`hr_contact_update`）、HR 办新员工入职（`hr_onboarding_create`）、HR 办员工调岗（`hr_transfer_apply`）
- **10 个文件工具**（`workspace.files`）在本人的工作区读写和检索文件、查询表格、交付定稿。文件写入属于 `LOCAL`，由沙箱和配额限制。上传文件后可以从“我的文件”预览或下载。
- **4 个通用工具**（`workspace.common`）负责计划、计算、提问和可视化。提问属于 `INTERACTIVE`，只有会话本人能回答。卡片选项和输入框都能继续原来的任务。

### 外部系统如何使用同一场景

MCP 适用于查询（`NONE`）和经审批的业务写入（`OUTWARD`）。绑定 `LOCAL` 或 `INTERACTIVE` 的场景不能开启无状态 MCP。需要对外提供查询时，可单独发布仅绑定查询工具的场景。

在“场景编排”绑定工具并发布。管理员用 `GET /api/v1/admin/mcp/scenes` 查看场景，确认允许角色和写工具审批兜底后，在“MCP 场景暴露”打开开关。开关以场景标识存入 `mcp_scene_exposures`，默认关闭。

客户端按 `POST /mcp/{agentId}` 接入。比如在 `/mcp/recruit-talent` 调用 `tools/list`，有权限的人能看到简历工具。换到 `/mcp/hr-self-service` 就会看到员工自助场景生效版本中的可用工具。每次发现和调用都重新校验权限。只读调用写脱敏审计，写操作进入所属场景的审批流程。申请人在原端点用 `astra_approval_status_get` 查进度。可在“MCP 调用审计”按场景标识筛选记录。

---

## 3. 代码目录怎么分工？（把 13 个文件夹分成 4 层就懂了）

不要被根目录下一堆 `astra-xxx` 吓到，它们其实是按**“四层分工”**摆好的：

```mermaid
flowchart TD
    A["第 4 层：门面层（跟浏览器及外部 Agent 打交道）<br/>astra-web（前端 Vue3 网页） + astra-server（后端接口与任务调度） + astra-mcp（对外受控 MCP 服务）"]
    B["第 3 层：外接手脚层（连外部软件）<br/>astra-store-db（GaussDB 账本与 Redis 通知） | astra-model-springai（连大模型）<br/>astra-search-es7（用 Spring ElasticsearchTemplate 搜制度） | astra-extend（hr、recruit 与 workspace 共 31 个工具）"]
    C["第 2 层：安全大脑层（管流程与权限，纯 Java）<br/>astra-core（核心安全管控） + astra-loop-default（步骤推进器） + astra-spi（接口标准）"]
    D["第 1 层：记账本底层（最基础的数据格式，纯 Java）<br/>astra-protocol（事件格式、加密、哈希） + astra-ledger（记账与防篡改检查）"]

    A --> B
    B --> C
    C --> D
```

> 还有一个测试专用文件夹 `astra-testkit`：里面装了“假大模型”和“假人事系统”，让你不用装数据库、不用联网，几秒钟就能在本地把整套流程跑通测试。

**代码里有一条死规矩**：只许上层调用下层，**第 1、2 层（纯 Java 核心）里绝对不许出现 Spring 或数据库代码**。这样核心逻辑特别干净，一眼就能看明白。

### 数据库、通知和搜索各管什么？

- **GaussDB 负责记账。** 内网使用集中式 GaussDB 505，开发机用 openGauss 5.1.0，两边都采用 `A` 模式（Oracle 兼容）。[DbEventStore.java](../astra-store-db/src/main/java/com/company/hrms/astra/store/db/DbEventStore.java) 把会话事件写进账本。JSON 和列表以标准 JSON 字符串存入 `TEXT`，纯日期以 `YYYY-MM-DD` 存入 `VARCHAR(10)`。
- **Redis Pub/Sub 负责通知。** 处理请求的服务和员工网页连接的服务可能是两个副本。一个副本提交账本事务后，通过 [RedisBroadcast.java](../astra-store-db/src/main/java/com/company/hrms/astra/store/db/notify/RedisBroadcast.java) 通知其他副本。订阅恢复后，[SseHub.java](../astra-server/src/main/java/com/company/hrms/astra/server/stream/SseHub.java) 按事件序号 `seq` 从数据库补拉遗漏的事件，重新计算审批待办数，再通过 SSE 更新网页。广播中不含工资条明文。
- **Elasticsearch 7.17 负责搜制度。** [Es7VectorStore.java](../astra-search-es7/src/main/java/com/company/hrms/astra/search/es7/Es7VectorStore.java) 通过 Spring `ElasticsearchTemplate` 先按权限和分类筛选。默认的 `bm25` 按关键词和短语匹配，不调用向量服务。启用 `hybrid` 时，再按向量相似度检索，由应用合并两份排序结果（RRF）。[Es7ClientConfiguration.java](../astra-search-es7/src/main/java/com/company/hrms/astra/search/es7/Es7ClientConfiguration.java) 统一设置 `compatible-with=7` 协议头，批量写入保留 NDJSON 格式。

本地默认开启 `astra.db.init-schema`，启动时先运行 [MCP 幂等升级脚本](../astra-store-db/src/main/resources/schema/upgrade-mcp-v1.4-to-v1.5.sql)，再执行[核心建表脚本](../astra-store-db/src/main/resources/schema/astra-schema.sql)（v1.6 共 23 张表）和 [Mock HRMS 建表脚本](../astra-store-db/src/main/resources/schema/mock-hrms-schema.sql)（8 张表）。全库不设物理外键。清理过期会话时，应用在同一事务里先删关联的子表记录，最后删会话主记录。生产 Helm 默认关闭自动建表，由 DBA 预先执行脚本。

---

## 4. 跟着 3 个真实场景，看懂代码怎么跑

学代码最快的方法，是看用户点一下按钮后，代码走了哪几个核心文件。

### 场景一：员工问“我还有几天年假？”（最基础的查询流程）

```mermaid
sequenceDiagram
    actor 员工
    participant 接口 as ConversationController<br/>(接请求)
    participant 推送 as SseHub<br/>(推送到网页)
    participant 调度 as SessionRunner & LoopDriver<br/>(后台推进)
    participant 模型 as ModelStep<br/>(问大模型)
    participant 门卫 as ToolGate<br/>(查权限)
    participant 人事 as HrAttendancePlugin<br/>(查数据)

    员工->>接口: 发送“我还有几天年假？”
    接口->>调度: 放进收件箱(Inbox)，唤醒后台线程
    调度->>模型: 拼好提示词 + 可用工具清单，发给大模型
    模型-->>调度: 大模型回复：“我想调用 hr_leave_balance 工具”
    调度->>门卫: 检查：他有权限吗？查的是他自己吗？参数格式对吗？
    门卫-->>人事: 检查通过！去人事系统查余额
    人事-->>调度: 拿到结果：“剩余年假 5 天”，记入账本
    调度->>模型: 把“剩余 5 天”喂给大模型组织语言
    模型-->>调度: 返回回答文本
    调度-->>推送: 通过 Redis 转发加密文本片段
    推送-->>员工: 经 SSE 逐段显示“您目前剩余年假 5 天。”
```

**对应的关键源码文件（点击可看）**：
1. 接消息接口：[ConversationController.java](../astra-server/src/main/java/com/company/hrms/astra/server/session/ConversationController.java)（只把消息塞进收件箱就立刻返回，不卡住请求）
2. 流程总指挥：[DefaultLoopDriver.java](../astra-loop-default/src/main/java/com/company/hrms/astra/loop/defaultloop/DefaultLoopDriver.java)（全文件只有 **48 行**！决定下一步是问模型还是跑工具）
3. 拼提示词发给模型：[PromptComposer.java](../astra-core/src/main/java/com/company/hrms/astra/core/PromptComposer.java) 与 [ModelStep.java](../astra-core/src/main/java/com/company/hrms/astra/core/ModelStep.java)
4. 权限门卫：[ToolGate.java](../astra-core/src/main/java/com/company/hrms/astra/core/ToolGate.java)（拦截越权查询，比如普通员工偷传别人的工号 `rlzy_id` 会直接报错拦截）

---

### 场景二：员工问“查一下我上个月工资条”（为什么 AI 看不到金额？）

工资是绝密（代码里叫 **L4 级**）。如果把工资数字发给大模型，数据就流到外部模型服务器去了。项目用了**“一分为二、双路传输”**的办法：

```mermaid
flowchart LR
    A["人事系统返回：<br/>应发 20000，实发 16500"] --> B["HrPayrollPlugin 拆分结果"]
    B -- "第 1 路：假摘要（给大模型看）" --> C["只告诉大模型一句话：<br/>“工资条已生成在员工界面安全卡中”<br/>（没有任何数字！）"]
    B -- "第 2 路：真金额（给员工本人看）" --> D["用 AES-256-GCM 加密后存入 GaussDB 的 events.details_enc 列"]
    D --> E["员工在网页点击“解锁工资条”<br/>核对是本人后解密显示，关页面立刻清空内存"]
```

**对应的关键源码文件**：
- 拆分工资条：[HrPayrollPlugin.java](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrPayrollPlugin.java)（只有 32 行，非常直观）
- 前端解锁安全卡：[SecurePayslip.vue](../astra-web/src/components/SecurePayslip.vue)（切走页面自动清空工资数据）

---

### 场景三：员工说“帮我请明天一天年假”（领导审批 + 断网防重单）

写操作最怕两件事：**没经过领导同意就乱改**、**断网超时重复提交两次**。代码是这样防住的：

1. **第一步：先挂起等审批（`PARKED` 状态）**
   - 当 AI 提出要调 `hr_leave_apply`（请假工具）时，[ToolBatchRunner.java](../astra-core/src/main/java/com/company/hrms/astra/core/ToolBatchRunner.java#L79-L99) 发现这是一个外部写工具。
   - 它**不会执行请假**，而是生成一张“待审批单”，把当前对话**暂停挂起（`PARKED`）**，释放服务器资源。
   - 领导在“审批中心”点下**“同意”**后，审批结果先写入 GaussDB。事务提交后，服务通过 Redis Pub/Sub 发出唤醒信号。拿到会话写租约的副本从账本恢复进度，沿用本轮锁定的场景版本继续办理请假。
2. **第二步：调接口前先领“唯一凭证号”，超时绝不盲目重发**
   - 真正调人事系统请假前，[EffectRuntime.java](../astra-core/src/main/java/com/company/hrms/astra/core/EffectRuntime.java) 会先在数据库记一笔：“我准备发起请假了，凭证号是 `effectId-xxx`”。
   - **万一这时候网断了、超时了怎么办？** 人事系统到底建没建单，我们不知道。
   - 代码**绝对不会重新发一次请假请求**，而是拿着刚才那个凭证号去调人事系统的**查单接口**（`findReceiptByIdempotencyKey`）问：“刚才这笔单子成了吗？”
   - 如果连查单都查不出来，系统就会拉起一道**警戒围栏**（[UncertainEffectFence.java](../astra-core/src/main/java/com/company/hrms/astra/core/UncertainEffectFence.java)）：暂时拦住一模一样的请假请求，同时在管理员后台生成一张“人工对账单”，核实清楚后再放行。

---

## 5. 代码里常看到的 5 个词（白话翻译表）

读源码时遇到这几个高频词，按下面这张表理解就全通了：

| 代码里的词 | 白话翻译 | 为什么要这么搞 |
| --- | --- | --- |
| **`rlzyId`** | **员工唯一工号** | 全项目不用账号密码登录，统一靠请求头 `X-Rlzy-Id` 或网址参数识别是谁（禁止写 `userId` / `empId`） |
| **`Event` / `Reducer`** | **流水账 / 记账员** | 会话里每发生一件事就往 `events` 表追加一行；`Reducer` 负责检查新的一行合不合规矩（见 [Reducer.java](../astra-ledger/src/main/java/com/company/hrms/astra/ledger/Reducer.java)） |
| **`OpState` (`op.state`)** | **执行进度书签** | 记录当前这轮聊天走到哪一步了（准备问模型？还是正在跑第几个工具？）。服务器断电重启后，看一眼书签就能接着干 |
| **`AgentRevision`** | **锁定的场景版本号** | 每一轮对话开始时，锁定当时的提示词和工具版本。就算聊到一半管理员在后台改了配置，这一轮也按老规矩跑完，下一轮再换新版 |
| **`WriterLease`** | **会话写租约** | 多个副本都可能收到 Redis 唤醒信号，只有持有 GaussDB 有效租约的副本才能推进会话。租约默认有效 30 秒，每 10 秒续期（见 [DbWriterLeases.java](../astra-store-db/src/main/java/com/company/hrms/astra/store/db/DbWriterLeases.java)） |

---

## 6. 新手看代码的最佳顺序（只读这 6 个文件就能入门！）

不用把几百个文件全看一遍，按顺序看下面 **6 个短小核心的文件**，你就能掌握全项目 80% 的精髓：

1. **先看网页长啥样**：[Portal.vue](../astra-web/src/Portal.vue)（136 行，一眼看懂前端分哪 4 个页面、怎么切换员工身份）
2. **看有哪些账本事件**：[EventTypes.java](../astra-protocol/src/main/java/com/company/hrms/astra/protocol/EventTypes.java)（31 行，系统一生中会发生的所有动作都在这 22 个名字里）
3. **看循环怎么转起来**：[DefaultLoopDriver.java](../astra-loop-default/src/main/java/com/company/hrms/astra/loop/defaultloop/DefaultLoopDriver.java)（48 行，AI 循环调度的总开关）
4. **看权限怎么拦截**：[DataScope.java](../astra-spi/src/main/java/com/company/hrms/astra/spi/scope/DataScope.java)（104 行，员工、经理、HRBP、管理员四种数据范围怎么判断）与 [ToolGate.java](../astra-core/src/main/java/com/company/hrms/astra/core/ToolGate.java)（137 行，调工具前的安检门）
5. **看 HR 工具怎么写**：[HrAttendancePlugin.java](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrAttendancePlugin.java)（52 行）和 [HrPayrollPlugin.java](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrPayrollPlugin.java)（32 行）
6. **亲手断点跑一次（最推荐）**：不用装数据库，直接用 IDE 打开 `astra-testkit/src/test/java` 里的测试类点 Debug 运行，跟着断点走一圈就彻底明白了！

---

## 7. 本地动手跑起来的 3 条命令

```bash
# ① 核心逻辑测试无需启动外部容器
mvn -pl astra-protocol,astra-spi,astra-ledger,astra-core,astra-loop-default,astra-testkit test

# ② 启动 Docker / OrbStack 后，等待 openGauss、Redis 6.2.20 和 Elasticsearch 7.17.24 就绪
docker compose up -d --wait

# ③ 配好本地模型（默认 BM25 无需向量服务）后，在两个终端分别启动后端与前端
mvn -pl astra-server spring-boot:run
npm --prefix astra-web run dev
```

启动后打开浏览器访问 `http://localhost:5173/`，右上角可以随意切换“普通员工 / 部门经理 / HRBP / 管理员”体验所有功能！
