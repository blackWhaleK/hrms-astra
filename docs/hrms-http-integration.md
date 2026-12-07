# HRMS HTTP 对接与验收

`astra.hrms.mode=http` 启用标准工具的 HTTP 网关。基址使用 `astra.hrms.base-url`，目标主机须匹配 `astra.hrms.allowed-hosts`。路径可通过 `astra.hrms.paths.*` 覆盖。可选服务凭证由 `HRMS_SERVICE_TOKEN` 注入。`HRMS_SERVICE_AUTH_HEADER` 默认使用 `Authorization`，令牌按 Bearer 发送。自定义服务鉴权头使用 `X-` 前缀。

| 配置项 | 默认路由 | 上游返回 |
| --- | --- | --- |
| `paths.identity` | `GET /identity` | `HrmsGateway.Identity`。404 或 204 表示人员不存在 |
| `paths.subordinates` | `GET /subordinates` | 管辖人员标识字符串数组，可为空 |
| `paths.hrbp-scope` | `GET /hrbp-scope` | `deptIds` 字符串数组及 `departmentByRlzyId` 员工到部门映射 |
| `paths.read` | `POST /read` | 按 `ReadRequest.operation` 返回对应业务 JSON。本人档案、员工档案及工资条对象返回 `rlzy_id`，缺失工资条返回 JSON `null` |
| `paths.write` | `POST /write` | `WriteReceipt`，包含非空字符串 `receiptId` 及 `status` |
| `paths.receipts` | `GET /receipts` | 查询参数 `operation` 与原 `effectId`。返回 `WriteReceipt`，404 或 204 表示尚无确认 |

每次请求在 `X-Rlzy-Id` 和查询参数 `rlzy_id` 传入调用人。POST 请求体与 SPI 的 `ReadRequest`、`WriteRequest` 一致，包括 `target_rlzy_id` 与 `arguments`。写请求头 `Idempotency-Key` 和请求体 `effectId` 相同。上游根据调用人裁剪列表、搜索和汇总，返回值只包含该操作需要的业务字段。Astra 使用可信身份及范围快照拦截越权目标，并在档案工具结果进入模型前执行列级脱敏。

确定未落单的响应使用业务类 HTTP 4xx，返回 `{"code":"E_RELATION","effect":"none"}`。另外可使用 `E_FORBIDDEN` 或 `E_DATA_SCOPE`。只有确定原幂等键未产生业务副作用时才返回 `effect: "none"`。通用代理错误、408、429、5xx、超时和响应损坏均进入原键查单流程。读、写、查单的熔断状态相互隔离。`astra.hrms.timeout-ms` 默认 10000 毫秒，约束连接、连接池等待、响应和 socket 读取。`astra.hrms.circuit-breaker` 下的 `sliding-window-size`、`minimum-number-of-calls`、`failure-rate-threshold`、`open-wait` 和 `permitted-calls-in-half-open-state` 默认分别为 10、5、50、30 秒和 2。

HTTP 契约使用回环上游、隔离测试 schema 与 ES 索引验证。

```sh
mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am \
  -Dtest=HttpHrmsIntegrationTest,EffectRuntimeTest -Dsurefire.failIfNoSpecifiedTests=false test
```

真实模型套件单独指定 `DeepSeekAcceptance`，使用本机隔离库中的合成数据和确定性 Embedding 夹具。通过终端不回显的读取方式将凭证仅注入本次测试进程。

```sh
IFS= read -rs astra_deepseek_key
ASTRA_DEEPSEEK_LIVE=true SPRING_AI_OPENAI_CHAT_API_KEY="$astra_deepseek_key" \
  mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am \
  -Dtest=DeepSeekAcceptance -Dsurefire.failIfNoSpecifiedTests=false test
unset astra_deepseek_key
```
