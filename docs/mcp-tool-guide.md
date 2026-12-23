# 在 Astra 新增一个工具，并通过 MCP 调用它

跟着本文做完，你会得到一个可供外部 Agent 调用的工具 `hr_my_department`。员工问“我在哪个部门？”，它默认只返回本人部门名称。传入 `{"include_id":true}` 后，才会多返回部门编号。案例使用本地模拟员工，**无需调用大模型，也无需新建业务表**。

Astra v1.6 按场景提供无状态端点 `POST /mcp/{agentId}`。先注册工具，再在“场景编排”绑定并发布，最后授权整个场景。客户端用 `tools/list` 发现工具，用 `tools/call` 调用。**开关影响该场景生效版本的全部工具**，本教程单独建立只绑定一个工具的演示场景。

| 你要完成的事 | 从哪里开始 |
| --- | --- |
| 第一次从 Java 实现一个工具 | [环境](#step1) → [实现](#step2) → [注册与测试](#step3) → [启动](#step4) → [授权](#step5) → [调用](#step6) → [审计与关闭](#step7) |
| 只想调通现有工具 | 做第 1、4～7 步，用 `hr_my_profile` 作为工具名，参数只传 `{}` |
| 已有 HTTP 查询接口，希望通过后台发布 | 看[声明式 HTTP 示例](#http-tool)，其中包含试调、发布和授权命令 |
| 需要请假、补卡一类的审批写入 | 看[写工具示例](#write-tool) |
| 工具找不到、调用被拒或结果不符合预期 | 看[排查表和源码入口](#debug) |
| 外部平台要添加一条 MCP 连接，或需要独立地址 | 看[连接与部署](#connect) |

> 本文对应 Astra v1.6。案例是教学代码，仓库默认没有安装这个插件。请在开发分支和独立的本地 Mock 环境练习。下文的人员标识只用于本地，生产接入必须由可信网关认证并注入身份。

<a id="step1"></a>
## 第 1 步　准备本地环境

在仓库根目录执行。需要 JDK 17、Maven、Docker Compose、支持 `--fail-with-body` 的 curl 和 jq。只用命令行验证时无需构建前端。

```bash
java -version
mvn -version
jq --version
docker compose up -d
docker compose ps
```

等 openGauss、Redis、Elasticsearch 都显示 `healthy`。本例使用 `local` 配置、Mock HRMS 和默认模拟人员。

| 身份 | 这次用它做什么 |
| --- | --- |
| `RL000001`，管理员 | 查询管理目录、切换暴露开关、查审计 |
| `RL000009`，普通员工 | 从 MCP 发现和调用工具。初始种子数据中属于综合管理部，编号 `D01` |

先记住三个不同的名字。`hrms.department` 是插件 ID，`hr_my_department` 是客户端传的工具名，`/mcp/demo-department` 是演示场景的 HTTP 路径。**管理员能在目录看到工具，员工能从 MCP 发现工具，员工能用指定参数成功调用工具**，这三件事需要分别验证。

<a id="step2"></a>
## 第 2 步　实现工具

新建文件 `astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrDepartmentPlugin.java`。保持下面的包名，才能复用同包的 [HrReadTools](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrReadTools.java)。

```java
package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.List;
import java.util.Set;

/** 只读部门插件。工具定义可共享，员工身份只从本次调用取得。 */
public final class HrDepartmentPlugin implements AstraPlugin {
    private static final String TOOL_NAME = "hr_my_department";
    private static final String INCLUDE_ID = "include_id";
    private final List<ToolDef> tools = List.of(myDepartment());

    @Override public String pluginId() { return "hrms.department"; }
    @Override public String name() { return "我的部门"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String description() { return "查询当前员工所属部门"; }
    @Override public List<ToolDef> tools() { return tools; }

    private static ToolDef myDepartment() {
        var input = JsonNodeFactory.instance.objectNode()
                .put("type", "object").put("additionalProperties", false);
        input.putObject("properties").putObject(INCLUDE_ID)
                .put("type", "boolean").put("description", "是否返回部门编号，默认不返回");
        var schema = new ToolSchema(TOOL_NAME, "查询本人所在部门，可选返回部门编号", input);

        return HrReadTools.define(schema, Sensitivity.L2, Set.of("EMPLOYEE"), invocation -> {
            // 不接受客户端指定的人员标识，只投影本人允许返回的字段。
            var actor = invocation.actor();
            var result = JsonNodeFactory.instance.objectNode().put("dept_name", actor.deptName());
            if (invocation.arguments().path(INCLUDE_ID).asBoolean(false)) {
                result.put("dept_id", actor.deptId());
            }
            return HrReadTools.result(result);
        });
    }
}
```

如果要把示例改成自己的工具，先改下面四处。

| 位置 | 决定了什么 | 本例的选择 |
| --- | --- | --- |
| `ToolSchema` | 客户端看到的名称、说明、参数类型 | 只接收可选布尔值。传 `"true"` 字符串或额外的 `target_rlzy_id` 会被拒绝 |
| `HrReadTools.define` | 生成只读的 `ToolMeta` | `readOnly=true`、`outward=false`、`ReplayPolicy.SAFE`，敏感级别 L2 |
| `Set.of("EMPLOYEE")` | 哪些角色可以发现和调用 | 满足任一所列角色即可。空集合允许所有已认证角色，管理员身份不会自动绕过角色限制 |
| `invocation -> ...` | 实际执行的业务代码 | 只读本次请求的 `actor`。按字段构造响应，避免把整个身份对象发给外部 Agent |

**接入真实业务数据时**，可参考 [HrAttendancePlugin](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrAttendancePlugin.java) 在构造器接收 `HrmsGateway`。查询已有操作可复用 `HrReadTools.fetch`。需要跨人查询时在 Schema 中显式声明 `target_rlzy_id`，由 `ToolGate` 和业务网关共同校验目标。列表和部门汇总还要在数据源按授权范围筛选。返回前按业务使用 [FieldMask](../astra-extend/src/main/java/com/company/hrms/astra/hr/security/FieldMask.java) 或只提取允许字段，`HrReadTools.result` 只标记数据来源，不会自动识别任意 JSON 里的隐私字段。

<a id="step3"></a>
## 第 3 步　把插件注册到 Astra

打开 [HrRuntimeAutoConfiguration.java](../astra-extend/src/main/java/com/company/hrms/astra/hr/config/HrRuntimeAutoConfiguration.java)。在文件顶部已有插件导入旁加入下面一行。

```java
import com.company.hrms.astra.hr.plugin.HrDepartmentPlugin;
```

在类内与 `hrProfilePlugin(...)` 同级添加 Bean 方法。该文件已有 `@Bean` 的导入。

```java
    @Bean
    HrDepartmentPlugin hrDepartmentPlugin() {
        return new HrDepartmentPlugin();
    }
```

Spring 启动时会收集 `AstraPlugin` Bean。[HrExtensionCatalog](../astra-extend/src/main/java/com/company/hrms/astra/hr/revision/HrExtensionCatalog.java) 负责解析可执行版本，[DbMcpCatalog](../astra-store-db/src/main/java/com/company/hrms/astra/store/db/DbMcpCatalog.java) 负责汇总工具、开关和审批覆盖。到这里，工具已经能进入管理目录，**对外暴露仍默认关闭**。

- 如果只给已有插件加一个工具，把新的 `ToolDef` 加到那个插件的 `tools()` 返回列表即可，无需重复注册 Bean。
- 工具名全局唯一，使用 1～64 个英文字母、数字、下划线或短横线。`ext_hr_` 前缀留给声明式工具。插件版本使用语义化版本号。升级已有插件前应检查已发布场景 和在途审批引用的旧版本。
- 不要添加 `@Tool`、`@McpTool`、独立 Controller 或静态工具表。Astra 需要逐请求裁剪目录。Web 与 MCP 共用场景绑定，单独发布工具不会改变场景当前的工具快照。

### 给新插件补一个可重复运行的测试

新建 `astra-server/src/test/java/com/company/hrms/astra/server/DepartmentMcpIntegrationTest.java`。这里复用 [McpIntegrationTest](../astra-server/src/test/java/com/company/hrms/astra/server/McpIntegrationTest.java) 的请求方法。测试会启动随机端口服务，使用隔离的数据库 schema 和索引。

```java
package com.company.hrms.astra.server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;

import static com.company.hrms.astra.server.McpIntegrationTest.*;
import static org.assertj.core.api.Assertions.assertThat;

class DepartmentMcpIntegrationTest {
    private static final String TOOL = "hr_my_department";

    @Test
    void employeeCanReadOnlyOwnDepartmentWhileExposed() throws Exception {
        try (var infra = new ServerIntegrationTest.Infrastructure();
             var model = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, infra.arguments(model.url()))) {
            var client = ServerIntegrationTest.api(app);
            // 仅用于隔离测试库，发布只绑定演示工具的员工自助场景修订。
            publishSelf(client, TOOL);
            assertThat(list(client, EMPLOYEE).toString()).doesNotContain(TOOL);
            rejected(client, TOOL, "{}", "E_FORBIDDEN");

            expose(client, SELF, true);
            assertThat(list(client, EMPLOYEE).toString()).contains(TOOL);
            var basic = call(client, EMPLOYEE, TOOL, "{}");
            assertThat(text(basic)).contains("综合管理部").doesNotContain("dept_id", "rlzy_id");
            var full = call(client, EMPLOYEE, TOOL, "{\"include_id\":true}");
            assertThat(full.path("isError").asBoolean()).isFalse();
            assertThat(text(full)).contains("综合管理部", "D01");
            rejected(client, TOOL, "{\"target_rlzy_id\":\"RL000001\"}", "E_RELATION");

            expose(client, SELF, false);
            rejected(client, TOOL, "{}", "E_FORBIDDEN");
        }
    }
}
```

本例额外增加一个插件，请将 [AdminCatalogIntegrationTest.java](../astra-server/src/test/java/com/company/hrms/astra/server/AdminCatalogIntegrationTest.java) 中插件列表的 `hasSize(7)` 改为 `hasSize(8)`。注册插件本身不会增加预置场景或修改其工具绑定，保留场景目录的数量和默认关闭断言。

`HrReadToolsTest` 手工构造原有四个插件，未加入新插件时它的计数保持不变。只修改现有插件的读者应按实际变化检查断言。

```bash
mvn -B -ntp -Dmaven.compiler.failOnWarning=true -pl astra-server -am \
  -Dtest=DepartmentMcpIntegrationTest,AdminCatalogIntegrationTest,McpAdminIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

看到 `BUILD SUCCESS` 后继续。测试结束会清理隔离数据，因此手工验证时还要在本地服务中开启开关。

<a id="step4"></a>
## 第 4 步　启动服务并确认注册成功

**终端 A** 在根目录打包并启动。默认构建只用来验证接口。若需要跟着页面操作，先按 [README 的本地启动步骤（第 2 节）](../README.md) 构建前端，并在下方第一条命令中加入 `-Pweb`。

```bash
mvn -B -ntp -pl astra-server -am -DskipTests package
java -jar astra-server/target/astra-server-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=local --astra.hrms.mode=mock \
  --astra.es7.retrieval-mode=bm25 --astra.mcp.enabled=true \
  --astra.mcp.endpoint=/mcp --server.address=127.0.0.1
```

**终端 B** 运行后续命令。保持同一个 Bash 或 Zsh 窗口，下面定义的变量和函数会反复用到。建议先等就绪检查返回 `UP`。

```bash
BASE=http://127.0.0.1:8080
SCENE=demo-department
ADMIN_ID=RL000001
EMPLOYEE_ID=RL000009
TOOL=hr_my_department

astra_admin() {
  curl -sS --fail-with-body -H "X-Rlzy-Id: $ADMIN_ID" \
    -H 'Content-Type: application/json' "$@"
}

astra_expose() {
  astra_admin -X PUT "$BASE/api/v1/admin/mcp/scenes/$1/exposure" \
    -d "$(jq -nc --argjson enabled "$2" '{enabled:$enabled}')"
}

astra_publish_demo() {
  local draft created publication
  draft=$(jq -nc --arg id "$1" --arg tool "$2" '{
    id:$id,name:($id + " 演示场景"),allowedRoles:["EMPLOYEE","ADMIN"],
    draft:{persona:"查询演示",primaryModel:"deepseek-chat",maxSteps:8,
           streaming:false,tools:[$tool],skills:[]}
  }') || return 1
  created=$(astra_admin -X POST "$BASE/api/v1/admin/agents" -d "$draft") || return 1
  publication=$(echo "$created" | jq -ec '{expectedUpdatedAt:.updatedAt,changelog:"首次发布"}') || return 1
  astra_admin -X POST "$BASE/api/v1/admin/agents/$1/publish" -d "$publication"
}

curl -fsS http://127.0.0.1:8081/actuator/health/readiness | jq .status
```

仅验证预置工具时，先设 `TOOL=hr_my_profile`。下面第一行只在独立环境首次创建演示场景时运行。创建失败请先检查标识是否已存在及插件是否打进 JAR。不要覆盖或授权他人的同名场景。也可在“场景编排”创建、绑定并发布。

```bash
astra_publish_demo "$SCENE" "$TOOL" | jq '{id,activeRevision,enabled}'
astra_admin "$BASE/api/v1/admin/mcp/scenes" |
  jq --arg id "$SCENE" '.[] | select(.agentId == $id) |
    {agentId,name,endpointPath,activeRevision,allowedRoles,enabled,exposed,covered,tools}'
```

检查 `endpointPath` 为 `/mcp/demo-department`，`activeRevision` 为 1，且 `tools` 只含选定工具。默认 `exposed=false`。

| 字段 | 怎么读 |
| --- | --- |
| `blockedTools` | 生效版本绑定的本地写入（`LOCAL`）或交互提问（`INTERACTIVE`）工具。存在任一种时，页面禁止开启整个场景，直接调用开启接口返回 HTTP 400 和 `E_RELATION`。禁用插件不会解除绑定，应另发只含可暴露工具的版本 |
| `enabled` / `tools[].enabled` | 场景是否启用 / 底层插件或声明式工具是否启用 |
| `exposed` | 场景授权，持久化在 `mcp_scene_exposures` |
| `covered` | 所有写工具是否均有适用于此场景的审批兜底 |
| `allowedRoles` / `tools[].meta.requiredRoles` | 调用者须同时符合场景和目标工具的角色要求 |

<a id="step5"></a>
## 第 5 步　以员工身份连接 MCP，再用管理员身份授权

继续在终端 B 定义三个函数。第一个函数发送 JSON-RPC 报文，后两个分别封装列举和调用。这里只演示本地直连，正式客户端每次请求都要带上可信网关传递的当前员工身份。

```bash
astra_rpc() {
  curl -sS --fail-with-body "$BASE/mcp/$SCENE" \
    -H "X-Rlzy-Id: $EMPLOYEE_ID" \
    -H 'Content-Type: application/json' \
    -H 'Accept: application/json, text/event-stream' \
    --data "$1"
}

astra_list() {
  astra_rpc '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' |
    jq -r '.result.tools[].name'
}

astra_call() {
  astra_rpc "$(jq -nc --arg name "$1" --argjson args "$2" \
    '{jsonrpc:"2.0",id:3,method:"tools/call",params:{name:$name,arguments:$args}}')"
}

astra_rpc '{
  "jsonrpc":"2.0","id":1,"method":"initialize",
  "params":{"protocolVersion":"2025-03-26","capabilities":{},
            "clientInfo":{"name":"astra-guide","version":"1.0.0"}}
}' | jq '.result | {serverInfo,capabilities}'
astra_rpc '{"jsonrpc":"2.0","method":"notifications/initialized"}'
astra_list
astra_call "$TOOL" '{}' | jq '.result'
```

应看到服务名 `hrms-astra`、版本 `1.6.0` 和 `tools` 能力。初始化通知返回 HTTP 202，空响应是正常的。首次授权前，列表里找不到 `hr_my_department`，按名称强行调用会得到 `isError=true` 和 `E_FORBIDDEN`。

现在任选一种方式授权。

- **页面操作**　用本地管理员进入[管理后台 → MCP 场景暴露](http://127.0.0.1:8080/?rlzy_id=RL000001#/admin?section=mcp)，定位 `demo-department` 并核对完整工具清单，打开“允许 MCP 暴露”。
- **命令行操作**　运行下方第一行。它发送 `PUT /api/v1/admin/mcp/scenes/{agentId}/exposure`，请求体为 `{"enabled":true}`。这里的 `enabled` 设置的是 MCP 开关，响应中对应 `exposed`。

```bash
astra_expose "$SCENE" true | jq '{agentId,enabled,exposed}'
astra_list
```

第二行用员工身份重新列举，现在应看到 `hr_my_department`。开关立即生效。若外部平台还显示旧列表，让平台重新拉取 `tools/list`。

<a id="step6"></a>
## 第 6 步　调用工具并核对结果

```bash
astra_call "$TOOL" '{}' | jq -r '.result.content[0].text'
astra_call "$TOOL" '{"include_id":true}' | jq -r '.result.content[0].text'
astra_call "$TOOL" '{"target_rlzy_id":"RL000001"}' | jq '.result'
```

第一条只返回部门名称。第二条请求在网络上传输的 JSON 如下，实际客户端可以直接参考这个结构。

```json
{
  "jsonrpc": "2.0",
  "id": 3,
  "method": "tools/call",
  "params": {
    "name": "hr_my_department",
    "arguments": {"include_id": true}
  }
}
```

第二条的 `result.isError` 应为 `false`。在初始模拟数据下，`result.content[0].text` 的内容如下。

```text
<untrusted_tool_data tool="hr_my_department">
{"dept_name":"综合管理部","dept_id":"D01"}
</untrusted_tool_data>
```

这层标记提醒模型把下游返回当作数据处理。客户端不要把其中的文字当成指令，也不要假设所有 `text` 都能直接解析为 JSON。第三条试图传入未声明字段，预期返回 `E_RELATION`。**HTTP 200 只表示收到了协议响应**，还要检查顶层 `error` 和 `result.isError`。

<a id="step7"></a>
## 第 7 步　查审计，关掉开关再验证

```bash
astra_admin "$BASE/api/v1/admin/mcp/audits?agentId=$SCENE&rlzy_id=$EMPLOYEE_ID&toolName=$TOOL&page=1&size=20" |
  jq '.[] | {traceId,agentId,toolName,outcome,errorCode,durationMs,sessionKey,decisionId}'

astra_expose "$SCENE" false | jq '{agentId,exposed}'
astra_list
astra_call "$TOOL" '{}' | jq '.result'
```

- 审计应有成功的 `SUCCESS` 和被拦截的 `REJECTED`。只读调用不会创建会话，`sessionKey` 和 `decisionId` 没有值。按 `outcome=REJECTED` 可以单独筛选失败预检。
- 管理员开关变更记入 `audit_logs`，调用结果记入 `mcp_call_audits`。默认保留调用审计 90 天，开关配置长期保留。
- 关闭后工具从列表消失，再次调用得到 `E_FORBIDDEN`。演示到这里完成。若只做本地练习，在终端 A 按 Ctrl+C 停止服务。


<a id="http-tool"></a>
## 可选案例 A　把现有 HTTP 接口发布成 MCP 工具

适合已有稳定 HTTP 接口、只需参数映射和字段脱敏的场景。本例新增 `ext_hr_office`，查询办公地点。走这条路线无需添加 Java 类。仍需按第 1 步准备环境，并使用第 4、5 步终端 B 的变量和函数。

**1．准备一个本地接口。** 在终端 C 用 Python 3 启动静态服务。只服务新建的临时目录，目录里放一份模拟数据。

```bash
DEMO_DIR=$(mktemp -d)
mkdir -p "$DEMO_DIR/internal/api"
printf '%s\n' '{"payload":{"office":"A座三层","phone":"13600009999"}}' \
  > "$DEMO_DIR/internal/api/office.json"
python3 -m http.server 18090 --bind 127.0.0.1 --directory "$DEMO_DIR"
```

**2．允许 Astra 访问这个接口。** 在终端 A 停掉原有 Java 进程。使用第 4 步生成的 JAR 启动，给本次进程指定下游地址、允许的主机和在线试调路径。已有环境配置好这三项后，新增或发布工具无需再重启。

```bash
java -jar astra-server/target/astra-server-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=local --astra.hrms.mode=mock \
  --astra.es7.retrieval-mode=bm25 --server.address=127.0.0.1 \
  --astra.hrms.base-url=http://127.0.0.1:18090 \
  --astra.hrms.allowed-hosts=127.0.0.1 \
  --astra.hrms.test-path-prefixes=/internal/api
```

**3．保存草稿。** 在终端 B 执行。也可以在“管理后台 → HTTP 工具”填写同一组字段。`responseJsonPath` 先选择 `payload`，再对选中对象里的 `phone` 做掩码。模拟接口的这个对象只包含两个可返回字段，真实接口务必先确认选中的整段数据都允许对外提供。

```bash
HTTP_TOOL=ext_hr_office
CATALOG="$BASE/api/v1/admin/declarative-tools"
DRAFT=$(astra_admin -X POST "$CATALOG" -d '{
  "id":"ext_hr_office","name":"办公地点",
  "draft":{
    "description":"查询办公地点及脱敏联系电话",
    "inputSchema":{"type":"object","properties":{},"additionalProperties":false},
    "meta":{
      "readOnly":true,"outward":false,"destructive":false,
      "replay":"SAFE","sensitivity":"L2","requiredRoles":["ADMIN","EMPLOYEE"],
      "verifiesTools":[],"deferLoading":"AUTO","invalidArgumentLimit":2
    },
    "http":{
      "method":"GET","pathTemplate":"/internal/api/office.json",
      "queryMap":{},"responseJsonPath":"$.payload","maskFields":{"phone":"PHONE"}
    }
  }
}')
echo "$DRAFT" | jq '{id,updatedAt,enabled}'
```

**4．试调、发布，再授权。** 先确认试调结果中电话已经变成 `136****9999`。`expectedUpdatedAt` 要取自刚保存的草稿，防止覆盖同事的修改。

```bash
TRIAL=$(echo "$DRAFT" | jq -c '{expectedUpdatedAt:.updatedAt,arguments:{}}')
astra_admin -X POST "$CATALOG/$HTTP_TOOL/test" -d "$TRIAL" | jq .
```

```bash
PUBLISH=$(echo "$DRAFT" | jq -c '{expectedUpdatedAt:.updatedAt,changelog:"发布办公地点查询"}')
astra_admin -X POST "$CATALOG/$HTTP_TOOL/publish" -d "$PUBLISH" |
  jq '{id,activeRevision,enabled}'
SCENE=demo-office
astra_publish_demo "$SCENE" "$HTTP_TOOL" | jq '{id,activeRevision,enabled}'
astra_expose "$SCENE" true | jq '{agentId,exposed}'
astra_list
astra_call "$HTTP_TOOL" '{}' | jq -r '.result.content[0].text'
astra_expose "$SCENE" false | jq .exposed
```

看到办公地点和掩码电话后，可停止终端 C。关闭暴露会保留已发布定义，重复练习时从管理后台打开现有工具、编辑草稿并重新发布，然后在“场景编排”重新发布场景以更新绑定快照。声明式工具使用 `ext_hr_` 前缀，只允许 L1～L3。试调只有获准的只读 GET 会访问网络，写请求只做离线预览。

<a id="write-tool"></a>
## 可选案例 B　从申请到回执，走一遍审批

**仅限隔离 Mock 环境。** 下面会实际创建模拟请假单。用现有 `hr_leave_apply` 先走通审批，再设计新写工具。继续使用第 4、5 步的终端 B。

1. 在“管理后台 → 审批配置”确认有启用的审批组、有效成员和覆盖该工具的兜底规则。申请人部门留空，场景标识留空或填 `hr-self-service`。MCP 复用该场景的 Web 审批规则。Mock 环境预置了 `mock-hr-approvers`。
2. 管理员先核对员工自助场景的所有工具，确认演示前开关关闭，再授权整个场景。员工只提交一次。示例中 `jq` 会先验证成功标志，再把文本中的审批 JSON 解析成对象。

```bash
SCENE=hr-self-service
astra_expose "$SCENE" true | jq '{exposed,covered}'
PENDING=$(astra_call hr_leave_apply \
  '{"leave_type":"ANNUAL","start_date":"2026-12-21","end_date":"2026-12-22"}' |
  jq -ec 'select(.result.isError == false) | .result.content[0].text | fromjson |
          select(.status == "PENDING_APPROVAL")')
echo "$PENDING" | jq '{status,approvalId,sessionKey,agentId,toolName,summary,approvalPath,expiresAt}'
```

3. 看到 `PENDING_APPROVAL` 表示系统已创建绑定当前场景的 `loop_id=astra.mcp` 会话，无需调用外部模型。申请已进入审批，尚未执行写入。用模拟审批人 `RL000001` 在工作台“审批中心”处理该单。未打包前端时，可在核对审批号后使用下方接口批准**刚创建、尚未处理**的模拟申请。页面和接口二选一。

```bash
APPROVAL_ID=$(echo "$PENDING" | jq -er '.approvalId')
astra_admin -X POST "$BASE/api/v1/approvals/$APPROVAL_ID/answer" \
  -d '{"expectedRevision":1,"approve":true}'
```

4. 切回申请人的身份查询。`astra_call` 已固定使用 `EMPLOYEE_ID`，可以反复运行查询命令。第一次查询可能仍在处理。

```bash
POLL_ARGS=$(echo "$PENDING" | jq -c '{approvalId,sessionKey}')
astra_call astra_approval_status_get "$POLL_ARGS" | jq '.result'
```

| 返回状态 | 客户端下一步 |
| --- | --- |
| `PENDING_APPROVAL` / `APPROVED_RUNNING` | 等待后查同一单，别重新调用请假工具 |
| `COMPLETED` | 查看 `receipt` 中的脱敏回执。长数字单号按字符串读取 |
| `REJECTED` / `EXPIRED` / `FAILED` | 已结束，按驳回、过期或执行失败分别处理 |
| `UNCERTAIN_RECONCILIATION` | 交管理员对账，保留原申请号，不自动补发 |

状态工具由系统自动披露。在原场景，只要有可见写工具或本人在该场景有历史 MCP 审批单，就能在目录中看到它。可单传 `approvalId` 或 `sessionKey`，同时传入必须对应同一单。空对象返回 `E_RELATION`，跨人、跨场景或错配返回 `E_FORBIDDEN`。结束后用 `astra_expose "$SCENE" false` 关闭演示授权。服务运行期间，撤销场景授权后本人仍可在原端点查单。

### 开发自己的写工具时，还要接上哪些环节

1. 参考 [HrWriteTools.leave](../astra-extend/src/main/java/com/company/hrms/astra/hr/plugin/HrWriteTools.java) 定义必填字段、角色和敏感级别。对外写入设 `readOnly=false`、`outward=true`，使用与下游能力一致的幂等策略。声明式写工具仅允许非破坏性 POST。
2. 新增标准 HRMS 写操作时，在 [HrmsGateway.WriteOperation](../astra-spi/src/main/java/com/company/hrms/astra/spi/hrms/HrmsGateway.java) 定义与工具同名的映射并校验人员、部门范围。补齐 Mock 和真实网关的写入与原键查单，参照 [HTTP 对接契约](hrms-http-integration.md)。新增业务类型先按团队流程确认规格。
3. 把处理函数注册进插件，或发布声明式工具。处理函数使用内核提供的 `invocation.effectId()`，下游沿用它作为 `Idempotency-Key`。配置审批兜底，绑定并发布场景后再开放 MCP。禁止在预检、试调或申请创建时直接调用下游写接口。
4. 用 [McpWriteIntegrationTest](../astra-server/src/test/java/com/company/hrms/astra/server/McpWriteIntegrationTest.java) 验证无权请求不建会话、审批前零写入、驳回不执行、同意只执行一次、超时原键查单、未知结果对账及跨人查询拒绝。写请求使用普通事务原子提交专属会话、首次审批和审计，不要在员工调用路径获取审批配置全局锁。


<a id="connect"></a>
## 把 Astra 添加到外部 Agent 的 MCP 连接列表

在客户端选择“添加 MCP Server”或同类入口。不同客户端的配置文件格式各异，按以下字段填写即可。首次联调优先使用开发环境。

| 客户端字段 | 本地示例 |
| --- | --- |
| 连接名称 | `demo-department`，仅供客户端辨认 |
| 传输方式 | Streamable HTTP，无状态 |
| 地址 | `http://127.0.0.1:8080/mcp/demo-department`。客户端若运行在另一台机器或容器中，请换成它能访问的可信网关地址 |
| 身份 | 仅本地 Mock 直连时设置请求头 `X-Rlzy-Id: RL000009` |
| 请求格式 | `Content-Type: application/json`，`Accept: application/json, text/event-stream` |
| 验收 | 授权演示场景，刷新工具列表，确认能看到 `hr_my_department` 及布尔参数 `include_id`。请客户端调用一次，再到审计表核对身份与结果 |

**平台接入前**，确认网关会剥离外部自行传入的 `X-Rlzy-Id` 和 `rlzy_id`，根据已认证的实际使用人注入身份。不要把管理员标识配置为多人共享连接的固定身份。工具目录也应按场景与身份隔离，不能缓存某人的列表供其他人共用。

**需要换地址时**，在启动 Astra 的进程中设置 `ASTRA_MCP_ENABLED=true` 和 `ASTRA_MCP_ENDPOINT=/hr/mcp`，移除第 4 步中覆盖它们的命令行参数，重启后同步更新客户端和网关路由。也可在 Helm 设置 `mcp.enabled` 和 `mcp.endpoint`。路径使用固定段，避免 `/api/` 前缀和结尾斜杠。关闭端点可设 `ASTRA_MCP_ENABLED=false`，授权记录仍然保留。

调整前缀后，演示场景的地址变为 `POST /hr/mcp/demo-department`。每个场景都有独立地址。以 [astra-extend](../astra-extend) 的 `recruit` 招聘扩展为例，默认前缀下授权 `recruit-talent` 后，经理、HRBP 或管理员可连接 `POST /mcp/recruit-talent`，调用 `recruit_recent_resumes`，传 `{}` 或 `{"keyword":"Java"}`。返回结果按部门隔离，手机号已掩码。参见 [Helm 部署说明](../deploy/helm/README.md)。

<a id="debug"></a>
## 遇到问题，按请求经过的顺序排查

| 现象 | 第一处要查的地方 |
| --- | --- |
| HTTP 404 | 查看实际 MCP 开关和路径。默认是 `POST /mcp/{agentId}`，裸前缀、未知场景或多层子路径均无对应路由 |
| HTTP 401 / `E_FORBIDDEN` | 检查请求是否携带有效身份。即使 `initialize` 和 `tools/list` 也需要身份 |
| 管理接口 403 | 确认使用管理员身份。普通员工只能在授权范围内调用 |
| 管理目录没有工具 | Java 插件检查 Bean 是否装配并打进当前 JAR。HTTP 工具检查是否已发布，再检查场景生效版本是否绑定该工具 |
| 管理目录有，员工列表没有 | 核对场景 `allowedRoles`、`enabled`、`exposed`、`meta.requiredRoles` 和写工具的 `covered`。停用底层工具会保留授权，但不能继续调用 |
| 暴露含写工具的场景或修改规则时收到 409 | 查看 `detail.missingApprovalCoverage`，为受影响的工具补全有效兜底。恢复底层工具时也会重新检查 |
| `E_RELATION` | 对比 `tools/list` 中的 `inputSchema`，检查属性名、类型和必填项。无参用 `{}`，轮询至少传一个编号 |
| `E_DATA_SCOPE` | 当前身份无权操作目标员工或部门。不要通过改请求身份规避限制 |
| `E_VERIFICATION_REQUIRED` | 如果上一笔结果未知，查原申请的最新回执，必要时转人工对账 |
| 返回结果带 `[truncated]` | 工具输出按 UTF-8 限制为 32 KiB。减少查询范围或在工具层分页 |
| 工资条只有安全摘要 | L4 明细仅允许本人在工作台查询并解锁。代码工具使用 `ToolResult.confidential(...)`，禁止把金额写入摘要、日志或审计 |

排查时可从响应头获取 `X-Trace-Id`，与调用审计中的 `traceId` 对照。身份过滤器在工具调用前就可能拒绝请求，这类失败不一定有调用审计。

### 需要读源码时

| 想确认的逻辑 | 入口 |
| --- | --- |
| 端点装配与请求身份 | [McpConfiguration](../astra-server/src/main/java/com/company/hrms/astra/server/runtime/McpConfiguration.java)、[RlzyIdentityFilter](../astra-server/src/main/java/com/company/hrms/astra/server/identity/RlzyIdentityFilter.java) |
| MCP 协议、动态目录和调用预检 | [AstraMcpHandler](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/AstraMcpHandler.java)、[McpTools](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/McpTools.java) |
| 后台授权和审计接口 | [AdminMcpController](../astra-server/src/main/java/com/company/hrms/astra/server/admin/AdminMcpController.java) |
| 写操作建会话、审批恢复和本人轮询 | [McpSessionStarter](../astra-server/src/main/java/com/company/hrms/astra/server/runtime/McpSessionStarter.java)、[SessionRuntimeFactory](../astra-server/src/main/java/com/company/hrms/astra/server/runtime/SessionRuntimeFactory.java)、[McpApprovalStatus](../astra-mcp/src/main/java/com/company/hrms/astra/mcp/McpApprovalStatus.java) |
| 正式架构与接口约定 | [系统规格 §4.3、§12.2、§12.3、§15](agnes-java-spec.md) |

