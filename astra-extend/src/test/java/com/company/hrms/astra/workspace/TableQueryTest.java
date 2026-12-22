package com.company.hrms.astra.workspace;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.workspace.format.TableQueryEngine;
import com.company.hrms.astra.workspace.format.XlsxDocumentCodec;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;

import static org.assertj.core.api.Assertions.*;

class TableQueryTest {
    @TempDir Path root;
    private final JsonMapper json = new JsonMapper();
    private final TableQueryEngine engine = new TableQueryEngine();

    @Test
    void filtersQuotedRecordsGroupsAndRanksWithoutFloatingPointLoss() throws Exception {
        var csv = root.resolve("a.csv");
        Files.writeString(csv, "\ufeff组,名,分\r\nA,\"甲,\n乙\",0.1\r\nA,\"甲,\n乙\",0.2001\r\nB,丙,0.2\nC,丁,90\n");
        var args = json.readTree("""
                {"filters":[{"column":"组","op":"in","value":["A","B"]},{"column":"分","op":">=","value":0.1}],
                 "groupBy":["组"],"metrics":[{"op":"COUNT"},{"op":"COUNT_DISTINCT","column":"名","as":"人数"},
                 {"op":"SUM","column":"分","as":"总分"},{"op":"AVG","column":"分"},{"op":"MIN","column":"分"},
                 {"op":"MAX","column":"分"}],"orderBy":[{"column":"总分","direction":"DESC"}],"limit":1}
                """);
        var result = engine.query(csv, args);
        assertThat(result.path("scannedRows").asInt()).isEqualTo(4);
        assertThat(result.path("matchedRows").asInt()).isEqualTo(3);
        assertThat(result.path("rows")).hasSize(1);
        assertThat(result.at("/rows/0").toString()).isEqualTo("""
                {"组":"A","COUNT":2,"人数":1,"总分":0.3001,"AVG_分":0.1501,"MIN_分":0.1,"MAX_分":0.2001}""");
    }

    @Test
    void streamsSelectedSheetAndEnforcesScanLimitEvenWithTopOne() throws Exception {
        var path = root.resolve("a.xlsx");
        try (var out = Files.newOutputStream(path)) {
            new XlsxDocumentCodec().write(json.readTree("""
                    [{"name":"空","rows":[]},{"name":"明细","rows":[["说明"],["金额"],[0.1],[0.2]]}]
                    """), out);
        }
        var args = json.readTree("""
                {"sheet":"明细","headerRow":2,"metrics":[{"op":"SUM","column":"金额"}]}
                """);
        assertThat(engine.query(path, args).at("/rows/0/SUM_金额").asText()).isEqualTo("0.3");
        var csv = root.resolve("many.csv");
        Files.writeString(csv, "name\n" + "a\n".repeat(100000));
        var limit = json.createObjectNode().put("limit", 1);
        assertThat(engine.query(csv, limit).path("scannedRows").asInt()).isEqualTo(100000);
        Files.writeString(csv, "b\n", StandardOpenOption.APPEND);
        assertThatThrownBy(() -> engine.query(csv, limit)).isInstanceOf(AstraException.class);
    }
}
