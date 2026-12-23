# HRMS Astra 部署

从仓库根目录构建带 Vue 工作台的 JAR 和容器镜像。

```sh
npm --prefix astra-web ci
npm --prefix astra-web run build
mvn -B -ntp -Pweb -DskipTests package
docker build -t hrms-astra:0.1.0-SNAPSHOT .
```

公网构建使用华为 GaussDB JDBC 506.0.0.b058。内网构建可给 Maven 命令追加 `-Dgaussdb.jdbc.groupId=com.huawei.gaussdb -Dgaussdb.jdbc.version=505.2.1.SPC0800`。

使用 A 模式数据库和普通业务账号。Chart 默认 `gaussdb.initSchema: false`，上线前请在同一业务 schema 依次执行 [MCP 幂等升级脚本](../../astra-store-db/src/main/resources/schema/upgrade-mcp-v1.4-to-v1.5.sql)、[核心建表脚本](../../astra-store-db/src/main/resources/schema/astra-schema.sql) 和 [Mock 建表脚本](../../astra-store-db/src/main/resources/schema/mock-hrms-schema.sql)。有建表权限的开发环境可设为 `true` 在启动时幂等执行。Redis 启用密码时在同一 Secret 中提供 `REDIS_PASSWORD`。通道默认按命名空间和发布名隔离，共享账本的所有副本须使用相同的 `redis.channelPrefix`。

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

## 工作区与华为 SFS

所有副本将同一块 `ReadWriteMany` 卷挂载到 `/mnt/sfs/astra-workspace`，与 `ASTRA_WORKSPACE_ROOT` 一致。部署前确认华为 SFS 存储类、容量、网络连通性和 UID/GID 10001 读写权限，跨节点验证文件锁与同目录原子改名。每人配额独立计算，总容量还须考虑用户数、回收站和临时文件。

- 默认 `workspace.persistence.enabled=true`。Chart 申请 `<发布名>-workspace`，容量 `100Gi`。将示例存储类 `csi-sfs` 替换为站点实际名称。PVC 带 `helm.sh/resource-policy: keep`，卸载后由运维保管，重装时可通过 `existingClaim` 复用。
- 已有 SFS 卷时将 `workspace.persistence.existingClaim` 指向同命名空间内的 RWX PVC，Chart 跳过创建。换卷前请停写并迁移数据。
- 仅在单副本临时测试时关闭持久化。此时各 Pod 使用独立的 `emptyDir`，删除 Pod 会丢失文件。

```sh
helm template astra deploy/helm --set workspace.persistence.storageClass=site-sfs,workspace.persistence.size=1Ti
helm template astra deploy/helm --set workspace.persistence.existingClaim=shared-sfs
helm template astra deploy/helm --set workspace.persistence.enabled=false,autoscaling.enabled=false,replicaCount=1
```

| values 参数 | 默认值 | 对应环境变量 |
| --- | ---: | --- |
| `workspace.maxUploadBytes` | 20971520 | `ASTRA_WORKSPACE_MAX_UPLOAD_BYTES` 和 multipart 的 `ASTRA_WORKSPACE_MAX_UPLOAD` |
| `workspace.maxRequestBytes` | 26214400 | `ASTRA_WORKSPACE_MAX_REQUEST`，同步 Nginx 请求体上限 |
| `workspace.maxWriteBytes` | 10485760 | `ASTRA_WORKSPACE_MAX_WRITE_BYTES` |
| `workspace.userQuotaBytes` | 1073741824 | `ASTRA_WORKSPACE_USER_QUOTA_BYTES` |
| `workspace.trashRetentionDays` | 7 | `ASTRA_WORKSPACE_TRASH_RETENTION_DAYS` |
| `retention.days` | 90 | `ASTRA_RETENTION_DAYS`，会话与有效文件共用 |

限额与天数必须为正整数。工具写入上限 ≤ 上传上限 ≤ 每人配额。整个请求须大于单文件上限，给 multipart 边界留出空间。Chart 将 multipart 两项自动转换为带 `B` 单位的字节数。直接运行 JAR 时按 [.env.example](../../.env.example) 同步设置。

## 招聘网关

`recruit.mode`（`ASTRA_RECRUIT_MODE`）默认 `mock`，使用内存简历，无需建表。切换 `http` 时，填写 `recruit.baseUrl`（`RECRUIT_API_BASE_URL`）和逗号分隔的精确主机白名单 `recruit.allowedHosts`（`RECRUIT_ALLOWED_HOSTS`）。网关向该地址追加 `/resumes/recent` 并发送 POST。超时由 `recruit.timeoutMs`（`RECRUIT_TIMEOUT_MS`）设置，默认 10000 毫秒。需要 Bearer 鉴权时，只在 `existingSecret` 添加可选键 `RECRUIT_SERVICE_TOKEN`，值中省略 Bearer 前缀。

## 按场景接入 MCP

服务版本为 `1.6.0`。默认启用无状态 Streamable HTTP，`mcp.enabled` 和 `mcp.endpoint` 分别映射到 `ASTRA_MCP_ENABLED` 和 `ASTRA_MCP_ENDPOINT`。后者只配置前缀，默认路由为 `POST /mcp/{agentId}`。例如前缀设为 `/internal/mcp` 后，招聘客户端要连接 `POST /internal/mcp/recruit-talent`。变更时同步更新网关与客户端。已认证请求访问裸前缀、未知场景或多层子路径会收到 404。

1. 从 v1.4 升级前停旧副本，备份业务库并按上文顺序执行脚本。升级脚本会移除旧工具授权，历史审计归入 `astra.mcp`，各场景默认关闭。开启自动初始化时服务按相同顺序执行。避免新旧副本混跑。
2. 在可信网关认证，剥离外部传入的 `X-Rlzy-Id` 和 `rlzy_id`，仅注入已验证的人员标识。Ingress 使用根路径前缀，禁止直连不可信网络。客户端发送 `Content-Type: application/json` 和 `Accept: application/json, text/event-stream`。
3. 在“场景编排”核对生效版本和允许角色，再到“MCP 场景暴露”逐场景授权。用 `GET /api/v1/admin/mcp/scenes` 检查端点及工具。若生效版本绑定 `LOCAL` 或 `INTERACTIVE` 工具，禁止开启。`OUTWARD` 工具须有适用于该场景的审批兜底。发布和回滚会改变对外工具集。
4. 写操作收到 `PENDING_APPROVAL` 后，由申请人在原场景端点用 `approvalId` 或 `sessionKey` 调用 `astra_approval_status_get`。撤销场景暴露后本人仍可查历史申请。关闭服务总开关会停止所有端点，包括轮询，授权和在途审批保留。
