# 在 Kubernetes 部署 HRMS Astra

[Chart](Chart.yaml) 要求 Kubernetes ≥ 1.23。以下命令从仓库根目录执行。[Dockerfile](../../Dockerfile) 直接复制已构建的服务 JAR，`-Pweb` 要求先生成 `astra-web/dist`。

```sh
npm --prefix astra-web ci
npm --prefix astra-web run build
mvn -B -ntp -Pweb -DskipTests clean package
docker build -t hrms-astra:0.1.0-SNAPSHOT .
```

公网默认使用 `com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058`。内网私服替换企业版驱动时无需改 `pom.xml`，给 Maven 命令追加 `-Dgaussdb.jdbc.groupId=com.huawei.gaussdb -Dgaussdb.jdbc.version=505.2.1.SPC0800` 即可。

## 发布前配置

将[默认值](values.yaml)中需要覆盖的项写入站点文件 `site-values.yaml`。设置集群可拉取的 `image.repository`、`image.tag`，填写 `ingress.host` 和 `ingress.tlsSecretName`。核对 [Deployment 注入的变量](templates/deployment.yaml) 与[应用配置](../../astra-server/src/main/resources/application-local.yml)。Chart 未指定 Spring Profile，默认加载 `local`，显式关闭开发身份切换。

- **可信网关**须认证 API、SSE 和 MCP 请求，覆盖外部 `X-Rlzy-Id`，无有效身份时拒绝请求，避免服务回退到客户端提供的 `rlzy_id`。限制直连。替换 `adminRlzyIds` 样例，名单会向 HRMS 角色追加 `ADMIN`。
- 用 `gaussdb` 配置 **A 模式业务库**。`initSchema` 默认关闭，先在同一 schema 依次执行 [MCP 升级](../../astra-store-db/src/main/resources/schema/upgrade-mcp-v1.4-to-v1.5.sql)、[核心表](../../astra-store-db/src/main/resources/schema/astra-schema.sql)、[模拟表](../../astra-store-db/src/main/resources/schema/mock-hrms-schema.sql)。从工具级 MCP 升级时先备份并停旧副本，脚本会删除旧授权表、为旧审计补 `astra.mcp`，需重新按场景授权。有 DDL 权限时可用 `gaussdb.initSchema=true` 自动按此顺序初始化。
- 共享账本的副本使用相同的 **Redis 通道前缀** `redis.channelPrefix`，默认按命名空间和发布名隔离。配置 `elasticsearch.uris` 指向 ES7。默认 `bm25`，Chart 未映射 ES 认证及检索模式变量，启用前需另行注入 `ES7_USERNAME`、`ES7_PASSWORD` 或 `ASTRA_ES7_RETRIEVAL_MODE`。切到 `hybrid` 需配置向量网关并重索引。
- **HRMS 和招聘网关**的 `hrms.mode`、`recruit.mode` 均默认 `mock`。切换到 `http` 时分别配置 `baseUrl` 和精确主机白名单 `allowedHosts`。见 [HRMS 契约](../../docs/hrms-http-integration.md)。招聘追加 `POST /resumes/recent`，超时由 `recruit.timeoutMs` 控制。
- 默认仅启用 **DeepSeek**。启用 `llm.providers.intranet.enabled` 时核对该档位的地址、模型、请求头和证书。`sslSkipVerify` 默认关闭，仅影响内网客户端。纯内网还需设 `llm.defaultProvider=intranet` 和 `llm.providers.deepseek.enabled=false`。

`existingSecret` 指向同命名空间的 Secret。凭据不要写入 values 或命令行，变更后滚动重启。

| 用途 | Secret 键 |
| --- | --- |
| 必填 | `DB_PASSWORD`、`ASTRA_DETAILS_AES_KEY`（Base64 编码的 32 字节密钥，所有副本共用，保留以解密历史明细） |
| 按需鉴权 | `REDIS_PASSWORD`、`HRMS_SERVICE_TOKEN`、`RECRUIT_SERVICE_TOKEN`（招聘传原令牌） |
| 按启用的服务提供 | `DEEPSEEK_API_KEY`、`XZ_LLM_ACCESS_CODE`、向量网关 `LLM_API_KEY` |

## 共享工作区

全部副本挂载同一 ReadWriteMany 卷到 `/mnt/sfs/astra-workspace`。验证跨节点可达、UID/GID 10001 可读写、文件锁和同目录原子改名。总容量需覆盖用户文件、回收站及临时文件。

- `workspace.persistence` 默认创建 [PVC](templates/workspace-pvc.yaml) `<发布名>-workspace`，容量 100Gi。将 `storageClass` 改为站点实际 SFS 存储类。卸载时保留该卷。
- 复用同命名空间 RWX 卷时设置 `workspace.persistence.existingClaim`，跳过建卷。换卷前停写并迁移数据。
- 仅单副本临时测试使用 `workspace.persistence.enabled=false`，同时关闭 `autoscaling.enabled` 并设置 `replicaCount=1`。Pod 删除时 `emptyDir` 数据丢失。

[限额校验](templates/_helpers.tpl)要求 `workspace.maxWriteBytes ≤ maxUploadBytes ≤ userQuotaBytes`，`maxRequestBytes` 大于单文件上限。Chart 同步配置 multipart 与 Ingress 请求上限。清理默认每天上海时间 02:15 运行，`retention.days` 默认 90 天，回收站单独用 `workspace.trashRetentionDays`，默认 7 天。

## 渲染与验收

```sh
helm lint --strict deploy/helm
helm template astra deploy/helm --namespace astra -f site-values.yaml
helm upgrade --install astra deploy/helm --namespace astra -f site-values.yaml
```

1. 默认 HPA 依赖 CPU 指标，范围 2–6 副本。滚动更新期间 Pod 摘流后经 `preStop` 等待 5 秒传播，再由 JVM 排空当前步骤、释放租约并提示 SSE 客户端重连。核对 [NetworkPolicy](templates/networkpolicy.yaml) 的 CNI 支持、控制器命名空间及标签。[Ingress](templates/ingress.yaml) 以根路径转发 8080，确认控制器应用 Nginx 注解，SSE 不缓冲、读写超时 3600 秒。
2. 探针直连 8081 的 `/actuator/health/liveness` 与 `/actuator/health/readiness`。就绪检查只覆盖接流状态和数据库，另验 Redis 通知、制度检索、对话与文件跨副本读写。配置 `networkPolicy.monitoringNamespace` 和 `networkPolicy.monitoringPodLabels` 后，受信监控可通过 Pod IP 访问 `/actuator/metrics`（已暴露核心指标：`astra.runner.active`、`astra.runner.queued`、`astra.runner.leases`、`astra.sse.connections`、`astra.retention.deleted`、`astra.retention.duration`）。
3. `mcp.enabled` 默认开启，`mcp.endpoint` 仅为前缀。管理员用 `GET /api/v1/admin/mcp/scenes` 核对 `activeRevision`、`covered` 和 `blockedTools`，再逐场景授权。在 `POST /mcp/{agentId}` 验证 `tools/list`（请求头 `Content-Type: application/json`、`Accept: application/json, text/event-stream`）。撤销场景暴露后本人仍可查历史申请，关闭总开关则轮询也停止。
