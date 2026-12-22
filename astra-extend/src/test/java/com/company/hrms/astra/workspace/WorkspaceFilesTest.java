package com.company.hrms.astra.workspace;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.protocol.*;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.tool.*;
import com.company.hrms.astra.workspace.config.WorkspaceProperties;
import com.company.hrms.astra.workspace.plugin.WorkspaceFilesPlugin;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

class WorkspaceFilesTest {
    @TempDir Path root;
    private final JsonMapper json = new JsonMapper();
    private final Actor actor = new Actor("RL01", "员工", null, null, List.of());
    private Map<String, ToolDef> tools;

    @BeforeEach
    void setup() {
        var sandbox = new UserSandbox(new WorkspaceProperties(root, 20 << 20, 10 << 20, 1L << 30, 7));
        tools = new ToolCatalog(PluginDefinition.from(new WorkspaceFilesPlugin(sandbox)).tools()).tools();
        assertThat(tools).hasSize(10);
        tools.values().forEach(tool -> {
            ToolGate.validateSchema(tool.schema());
            assertThat(tool.meta().requiredRoles()).isEmpty();
            assertThat(tool.meta().sensitivity()).isEqualTo(Sensitivity.L2);
        });
    }

    @Test
    void readsEditsMovesAndPresentsWithUserScope() throws Exception {
        var args = json.createObjectNode().put("path","outputs/a.txt");
        run("file_write", args.deepCopy().put("content","原文\n13800009999\n原文"));
        assertThatThrownBy(() -> run("file_edit", args.deepCopy().put("oldString","原文").put("newString","修订")))
                .isInstanceOf(AstraException.class);
        run("file_edit", args.deepCopy().put("oldString","原文").put("newString","修订").put("replaceAll",true));
        assertThat(run("file_read", args.deepCopy().put("offset",2).put("limit",1)).toString())
                .contains("13800009999").doesNotContain("修订");
        var copy = json.createObjectNode().put("sourcePath","outputs/a.txt").put("targetPath","b.txt");
        run("file_copy",copy);
        assertThatThrownBy(() -> run("file_copy",copy)).isInstanceOf(AstraException.class);
        run("file_move",copy.put("sourcePath","b.txt").put("targetPath","c.txt"));
        assertThat(run("file_present",args).get("sha256").asText())
                .isEqualTo(Sha256.hex("修订\n13800009999\n修订".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        run("file_delete",args.put("path","outputs"));
        assertThat(run("file_list",json.createObjectNode()).toString()).contains("c.txt").doesNotContain(".trash",".astra");
        assertThatThrownBy(() -> run("file_list", json.createObjectNode().put("rlzy_id","RL02"))).isInstanceOf(AstraException.class);
    }

    @Test
    void searchesByGlobSubstringAndBoundedRegex() throws Exception {
        var args = json.createObjectNode().put("path","outputs/a.csv");
        run("file_write",args.put("content","ABC,1\n" + "a".repeat(10000) + "!"));
        var query = json.createObjectNode().put("glob","outputs/*.csv").put("query","abc");
        assertThat(run("file_search",query).at("/hits/0/line").asInt()).isOne();
        assertThat(run("file_search",query.put("regex",true).put("query","^A.C")).path("hits")).hasSize(1);
        assertThatThrownBy(() -> run("file_search",query.put("query","(a+)+$"))).isInstanceOf(AstraException.class);
        assertThat(run("table_query",args.removeAll().put("path","outputs/a.csv")).get("scannedRows").asInt()).isOne();
    }

    @Test
    void preservesQuotaErrorWhenPoiWrapsTheOutputFailure() {
        var sandbox = new UserSandbox(new WorkspaceProperties(root, 20 << 20, 256, 1L << 30, 7));
        tools = new ToolCatalog(PluginDefinition.from(new WorkspaceFilesPlugin(sandbox)).tools()).tools();
        var args = json.createObjectNode().put("path", "outputs/a.xlsx");
        args.putArray("sheets").addObject().put("name", "表").putArray("rows").addArray().add("值");
        assertThatThrownBy(() -> run("file_write", args)).isInstanceOfSatisfying(AstraException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.E_QUOTA));
        assertThat(root.resolve("RL01/outputs")).isEmptyDirectory();
    }

    @Test
    void rejectsBadJsonAndTenMiBPlusOneWithoutLeakingBody() {
        var args = json.createObjectNode().put("path","a.json").put("content","私密文件正文");
        assertThatThrownBy(() -> run("file_write",args)).isInstanceOf(AstraException.class)
                .hasMessageNotContaining("私密文件正文");
        assertThatCode(() -> run("file_write", args.put("content", "{\"ok\":true}"))).doesNotThrowAnyException();
        var invalid = json.createObjectNode().put("path","a.json").put("oldString","true").put("newString","?");
        assertThatThrownBy(() -> run("file_edit", invalid)).isInstanceOf(AstraException.class);
        assertThat(root.resolve("RL01/a.json")).hasContent("{\"ok\":true}");
        args.put("path","a.txt").put("content","x".repeat((10 << 20) + 1));
        assertThatThrownBy(() -> run("file_write",args)).isInstanceOfSatisfying(AstraException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.E_QUOTA));
        assertThat(root.resolve("RL01/a.txt")).doesNotExist();
    }

    private JsonNode run(String name, JsonNode args) throws Exception {
        var tool = tools.get(name);
        var input = ToolGate.validate(tool.schema(), args.toString());
        String key = tool.meta().readOnly() ? null : UUID.randomUUID().toString();
        var result = tool.handler().execute(new ToolInvocation("session", actor, "use", input, key));
        assertThat(result.uiDetails()).isNull();
        return json.readTree(result.summaryText());
    }
}
