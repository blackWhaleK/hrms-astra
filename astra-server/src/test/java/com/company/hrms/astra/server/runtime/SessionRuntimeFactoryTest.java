package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SessionRuntimeFactoryTest {
    private static final String SCENE = "hr-self-service";

    @Test
    void onlyLegacyBridgeSessionsCanOmitTheRevision() {
        var start = JsonNodeFactory.instance.objectNode().put("loopId", DbMcpCatalog.MCP_ID).put("agentId", SCENE);
        assertThatExceptionOfType(AstraException.class)
                .isThrownBy(() -> SessionRuntimeFactory.bridgeRevision(SCENE, start))
                .extracting(AstraException::code).isEqualTo(ErrorCode.E_LEDGER_INTEGRITY);
        start.put("agentId", DbMcpCatalog.MCP_ID);
        assertThat(SessionRuntimeFactory.bridgeRevision(DbMcpCatalog.MCP_ID, start))
                .isEqualTo(new AgentRevision.Key(DbMcpCatalog.MCP_ID, 1));
    }

    @Test
    void rejectsInvalidRevisionNumbersInsteadOfCoercingThemToDifferentVersions() {
        var start = JsonNodeFactory.instance.objectNode().put("loopId", DbMcpCatalog.MCP_ID).put("agentId", SCENE);
        for (long revision : new long[]{0, -1, 4_294_967_297L}) {
            start.put("agentRevision", revision);
            assertThatExceptionOfType(AstraException.class)
                    .isThrownBy(() -> SessionRuntimeFactory.bridgeRevision(SCENE, start))
                    .extracting(AstraException::code).isEqualTo(ErrorCode.E_LEDGER_INTEGRITY);
        }
        start.put("agentRevision", 3);
        assertThat(SessionRuntimeFactory.bridgeRevision(SCENE, start)).isEqualTo(new AgentRevision.Key(SCENE, 3));
    }
}
