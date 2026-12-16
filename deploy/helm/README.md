# HRMS Astra 部署

从仓库根目录构建带 Vue 工作台的 JAR 和容器镜像。

```sh
npm --prefix astra-web ci
npm --prefix astra-web run build
mvn -B -ntp -Pweb -DskipTests package
docker build -t hrms-astra:0.1.0-SNAPSHOT .
```

公网构建使用华为 GaussDB JDBC 506.0.0.b058。内网构建可给 Maven 命令追加 `-Dgaussdb.jdbc.groupId=com.huawei.gaussdb -Dgaussdb.jdbc.version=505.2.1.SPC0800`。

使用 A 模式数据库和普通业务账号。Chart 默认 `gaussdb.initSchema: false`，上线前请在同一业务 schema 依次执行 [核心建表脚本](../../astra-store-db/src/main/resources/schema/astra-schema.sql) 和 [Mock 建表脚本](../../astra-store-db/src/main/resources/schema/mock-hrms-schema.sql)。有建表权限的开发环境可设为 `true` 在启动时幂等执行。Redis 启用密码时在同一 Secret 中提供 `REDIS_PASSWORD`。通道默认按命名空间和发布名隔离，共享账本的所有副本须使用相同的 `redis.channelPrefix`。

部署时在站点 values 中设置镜像仓库与标签、GaussDB、Redis 6.2.20、ES7、模型网关、HRMS 和入口域名。`existingSecret` 指向同命名空间中的 Secret，包含 `DB_PASSWORD` 和 `ASTRA_DETAILS_AES_KEY`。所有副本共享同一个 Base64 编码的 32 字节 AES 密钥。默认使用 mock HRMS。`hrms.mode=http` 启用[标准 REST 适配契约](../../docs/hrms-http-integration.md)，需要服务鉴权时在同一 Secret 添加 `HRMS_SERVICE_TOKEN`。身份由可信 HRMS 接入层提供，生产 Ingress 应位于该信任边界内。

### 模型档位

默认启用 DeepSeek。双档位部署需设置 `llm.providers.intranet.enabled=true`，填写站点的 `baseUrl`、`model` 和 `headers`。纯内网环境还需设置 `llm.defaultProvider=intranet`、`llm.providers.deepseek.enabled=false`。默认校验证书，`sslSkipVerify` 仅影响公司内网关的独立客户端。调用身份、流水号和时间由运行时生成。

在同一 Secret 按需提供 `DEEPSEEK_API_KEY`、`XZ_LLM_ACCESS_CODE` 和独立向量网关的 `LLM_API_KEY`。这些键均为可选引用，启用对应服务时需提供有效凭据。不要将凭据写进 values 或命令行参数。更新后滚动重启，确保各副本使用相同的档位目录。

```sh
helm lint --strict deploy/helm
helm template astra deploy/helm --namespace astra -f site-values.yaml
helm upgrade --install astra deploy/helm --namespace astra -f site-values.yaml
```

Chart 默认从两个副本启动，依靠集群资源指标 API 按 CPU 扩缩至 2–6 个副本。Ingress 使用兼容 `nginx.ingress.kubernetes.io` 注解的控制器，关闭 SSE 缓冲，读写超时均为 3600 秒。`ingress.tlsSecretName` 配置入口证书。滚动更新期间，Pod 摘流后先留出 5 秒传播，再由 JVM 排空当前步骤、释放租约并向 SSE 客户端发出重连信号。

业务 Service 只映射 `8080`。节点探针直连管理端口 `8081`，`/actuator/health/liveness` 检查进程，`/actuator/health/readiness` 同时检查接流状态和 GaussDB。NetworkPolicy 依赖集群 CNI 执行。业务端口允许指定 Ingress 控制器访问。填写 `networkPolicy.monitoringNamespace` 和 `monitoringPodLabels` 后，受信监控可通过 Pod IP 查询 `/actuator/metrics`。部署时将 `ingressControllerNamespace` 和 `ingressControllerPodLabels` 对齐集群实际控制器。

应用指标包括 `astra.runner.active`、`astra.runner.queued`、`astra.runner.leases`、`astra.sse.connections`、`astra.retention.deleted` 和 `astra.retention.duration`。保留期任务默认按上海时间每日 02:15 执行，`retention` 可覆盖保留天数、Cron 和时区。

## 受控 MCP 接入

默认启用无状态 Streamable HTTP 的 `POST /mcp`，工具默认全部关闭。通过 `mcp.enabled`、`mcp.endpoint` 分别设置 `ASTRA_MCP_ENABLED`、`ASTRA_MCP_ENDPOINT`。变更路径时同步更新网关路由。现有 Ingress 使用根路径前缀，须在可信网关完成认证，剥离外部传入的 `X-Rlzy-Id` 和 `rlzy_id`，仅注入已验证的人员标识。禁止将服务直接暴露到不可信网络。

升级前先在业务库执行幂等的 `astra-schema.sql`。客户端发送 `Content-Type: application/json` 和 `Accept: application/json, text/event-stream`。管理员在“管理后台 → MCP 对外暴露”按工具授权，写工具需要有效的兜底审批组规则。收到 `PENDING_APPROVAL` 后，申请人用 `approvalId` 或 `sessionKey` 调用 `astra_approval_status_get` 轮询，避免重复提交。关闭端点不会清除授权配置和在途审批单。
