# HRMS Astra 部署

从仓库根目录构建带 Vue 工作台的 JAR 和容器镜像。

```sh
npm --prefix astra-web ci
npm --prefix astra-web run build
mvn -B -ntp -Pweb -DskipTests package
docker build -t hrms-astra:0.1.0-SNAPSHOT .
```

部署时在站点 values 中设置镜像仓库与标签、PostgreSQL、ES7、模型网关、HRMS 和入口域名。`existingSecret` 指向同命名空间中的 Secret，包含 `PG_PASSWORD`、`LLM_API_KEY` 和 `ASTRA_DETAILS_AES_KEY`。所有副本共享同一个 Base64 编码的 32 字节 AES 密钥。默认使用 mock HRMS。`hrms.mode=http` 启用[标准 REST 适配契约](../../docs/hrms-http-integration.md)，需要服务鉴权时在同一 Secret 添加 `HRMS_SERVICE_TOKEN`。身份由可信 HRMS 接入层提供，生产 Ingress 应位于该信任边界内。

```sh
helm lint deploy/helm
helm template astra deploy/helm --namespace astra -f site-values.yaml
helm upgrade --install astra deploy/helm --namespace astra -f site-values.yaml
```

Chart 默认从两个副本启动，依靠集群资源指标 API 按 CPU 扩缩至 2–6 个副本。Ingress 使用兼容 `nginx.ingress.kubernetes.io` 注解的控制器，关闭 SSE 缓冲，读写超时均为 3600 秒。`ingress.tlsSecretName` 配置入口证书。滚动更新期间，Pod 摘流后先留出 5 秒传播，再由 JVM 排空当前步骤、释放租约并向 SSE 客户端发出重连信号。

业务 Service 只映射 `8080`。节点探针直连管理端口 `8081`，`/actuator/health/liveness` 检查进程，`/actuator/health/readiness` 同时检查接流状态和 PostgreSQL。NetworkPolicy 依赖集群 CNI 执行。业务端口允许指定 Ingress 控制器访问。填写 `networkPolicy.monitoringNamespace` 和 `monitoringPodLabels` 后，受信监控可通过 Pod IP 查询 `/actuator/metrics`。部署时将 `ingressControllerNamespace` 和 `ingressControllerPodLabels` 对齐集群实际控制器。

应用指标包括 `astra.runner.active`、`astra.runner.queued`、`astra.runner.leases`、`astra.sse.connections`、`astra.retention.deleted` 和 `astra.retention.duration`。保留期任务默认按上海时间每日 02:15 执行，`retention` 可覆盖保留天数、Cron 和时区。
