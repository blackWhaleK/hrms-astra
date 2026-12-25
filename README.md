# HRMS Astra

面向员工、经理、HRBP 和招聘人员的智能工作台。用户可以查制度、看工资条、发起请假或筛选简历。模型提出工具调用，Astra 检查身份和数据范围，拦截需要审批的写入，并记录可复核的执行轨迹。

以请假为例，员工提交申请后，会话挂起。审批人在「审批中心」作答，服务按原回合配置继续执行。若 HRMS 响应超时，Astra 用原幂等键查单。结果仍不明时，系统拦截本会话内参数相同的重复申请，交由管理员对账。

## 本地启动

准备 JDK 17、Maven、Node.js `^20.19.0 || >=22.12.0`、npm 和 Docker Compose。在仓库根目录执行。仅在受信任的开发环境中启动，[Compose](docker-compose.yml) 使用示例账户并对外映射了未启用认证的 ES7 端口。

```sh
docker compose up -d
docker compose ps
npm --prefix astra-web ci
npm --prefix astra-web run build
mvn -B -ntp -Pweb -DskipTests clean package
```

等 openGauss、Redis、Elasticsearch 都显示 `healthy`。默认 `local` 环境使用模拟 HRMS 和招聘数据，制度检索采用 BM25。**模型凭据是占位值**。要使用默认 DeepSeek 对话，先通过启动环境注入 `DEEPSEEK_API_KEY`，仅向获准的模型发送测试数据。Compose 读取 `.env`，直接执行 JAR 时须另行传入变量。

```sh
java -jar astra-server/target/astra-server-0.1.0-SNAPSHOT.jar
```

打开 [本地工作台](http://localhost:8080/)，选择模拟身份，从「员工自助场景」询问年假制度。可在另一终端用 `curl -fsS http://localhost:8081/actuator/health/readiness` 检查应用与数据库就绪状态。模型连通性需用实际对话验证。打包命令跳过了测试，[开发指南](docs/DEVELOPER.md)另列内存测试和全量回归命令。

## 使用入口

| 入口 | 用法与边界 |
| --- | --- |
| 独立门户 | 按角色选择员工自助、部门经理、HRBP 专员或招聘管理场景。场景随会话固定，切换模型在新回合生效。工资条明细只供本人按需解锁。 |
| 我的文件 | 可上传或引用已有文件。消息携带文件元数据。管理员为场景绑定工作区工具并发布后，工具可以读取正文、分析表格和交付文件。**读取和搜索结果可进入模型与账本**，请先确认数据可用范围。 |
| 对话与轨迹 | 在本人会话顶栏切换。按输入、模型、工具查看耗时和决策，点开模型请求可比较各步提示词和工具定义。 |
| 嵌入页 | 本地示例 `/?embed=1&rlzy_id=RL000009#/chat`。只显示对话工作台。页面核对 URL 身份和 `/api/v1/me`，生产入口必须由可信网关核验人员并覆盖身份头。 |
| 管理后台 | 管理场景版本、插件、Skill、声明式工具、审批路由、制度索引、对账、用量与审计。 |
| MCP | 管理员按场景开启，客户端连接 `POST /mcp/{agentId}`。业务写入返回审批编号，申请人用 `astra_approval_status_get` 查询进度。 |

## 配置与文档

- [环境变量示例](.env.example) · [本地配置](astra-server/src/main/resources/application-local.yml) · [内网配置](astra-server/src/main/resources/application-intranet.yml)。两个 Profile 均默认使用模拟 HRMS 和招聘网关，开启开发身份切换及两个模型档位。切换 `SPRING_PROFILES_ACTIVE=intranet` 后，仍须替换连接占位值、注入密钥并明确允许的档位。接入真实业务前设 `ASTRA_DEV_SWITCHER=false`，分别配置业务网关。
- [项目索引](AGENTS.md) · [进度](docs/PROGRESS.md) · [架构与接口](docs/agnes-java-spec.md) · [开发](docs/DEVELOPER.md) · [审核](docs/REVIEWER.md)
- [HRMS HTTP 对接](docs/hrms-http-integration.md) · [Helm 部署](deploy/helm/README.md)
