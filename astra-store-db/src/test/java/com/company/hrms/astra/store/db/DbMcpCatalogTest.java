package com.company.hrms.astra.store.db;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;

class DbMcpCatalogTest {
    @Test
    void validatesTheCatalogEndpointEvenWithoutAnMcpTransport() {
        for (String endpoint : List.of("/api/v1/mcp", "/mcp/", "/mcp/{id}", "mcp", "/tools//mcp", "/")) {
            assertThatIllegalArgumentException().isThrownBy(() -> new DbMcpCatalog(null, null, null, endpoint))
                    .withMessageContaining("MCP");
        }
        assertThatNoException().isThrownBy(() -> new DbMcpCatalog(null, null, null, "/internal-1/tools_v2"));
    }
}
