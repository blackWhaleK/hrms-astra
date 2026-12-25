# 标准 HRMS 工具的 HTTP 契约

设置 `ASTRA_HRMS_MODE=http`，指定 `HRMS_API_BASE_URL` 与 `HRMS_ALLOWED_HOSTS`（精确主机名，逗号分隔）。[适配器](../astra-extend/src/main/java/com/company/hrms/astra/hr/http/HttpHrmsGateway.java)按基址追加路径，禁用重定向及自动重试。可选 `HRMS_SERVICE_TOKEN` 默认以 Bearer 发送。若 `HRMS_SERVICE_AUTH_HEADER` 改成自定义 `X-` 头，则发送原值，不能占用 `X-Rlzy-Id`。

## 请求与响应

每次请求都在头 `X-Rlzy-Id` 和查询参数 `rlzy_id` 传调用人。POST 的 JSON 体含 `rlzy_id`、`operation`、`target_rlzy_id`、`arguments`，枚举和字段见 [HrmsGateway](../astra-spi/src/main/java/com/company/hrms/astra/spi/hrms/HrmsGateway.java)。上游按调用人裁剪搜索、列表和汇总，仅返回必要字段。成功响应直接返回 JSON，最大 1 MiB。

| `astra.hrms.paths` 下的键 | 默认路由 | 返回值与校验 |
| --- | --- | --- |
| `identity` | `GET /identity` | `Identity` 的 `rlzy_id` 必须匹配调用人。404 或 204 表示查无此人 |
| `subordinates` | `GET /subordinates` | 下属标识字符串数组，可为空 |
| `hrbp-scope` | `GET /hrbp-scope` | `deptIds` 数组与员工到部门的映射 `departmentByRlzyId` |
| `read` | `POST /read` | 按 `ReadOperation` 返回。档案与工资条须含目标 `rlzy_id`，无工资条返回 JSON `null`，工资条仅限本人 |
| `write` | `POST /write` | 请求体另含 `effectId`，与头 `Idempotency-Key` 一致。上游按此键去重，返回非空字符串 `receiptId`、`status` |
| `receipts` | `GET /receipts` | 查询参数另含 `operation` 和原 `effectId`。返回同格式回执，404 或 204 表示尚未确认 |

## 写入失败与验收

仅在确定未落单时返回 4xx（排除 408、429）及 `{"code":"E_RELATION","effect":"none"}`。另允许 `E_FORBIDDEN`、`E_DATA_SCOPE`。超时、代理错误、响应损坏等无法确认的结果按原键查单。仍无回执时保留围栏，转人工对账，禁止换键重发。

读、写、查单分别熔断。`HRMS_TIMEOUT_MS` 默认 10000 毫秒，各自约束建连、连接池等待、响应和套接字读取。阈值见 [HttpHrmsProperties](../astra-extend/src/main/java/com/company/hrms/astra/hr/config/HttpHrmsProperties.java)。启动[本地依赖](../docker-compose.yml)后，用回环 HRMS 和模拟模型验证身份范围、拒绝、查单、熔断与脱敏。

```sh
mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am \
  -Dtest=HttpHrmsIntegrationTest,EffectRuntimeTest -Dsurefire.failIfNoSpecifiedTests=false test
```
