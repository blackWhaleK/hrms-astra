package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.protocol.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;

import static com.company.hrms.astra.store.pg.PgEventStoreTest.assertCode;
import static com.company.hrms.astra.store.pg.PgTestEvents.JSON;
import static org.assertj.core.api.Assertions.assertThat;

class PgContentBlobStoreTest {
    @Test
    void reusesContentDigestUpdatesLastSeenAndRejectsWrongKind() {
        try (var database = new PgTestDatabase()) {
            var store = database.contentBlobs();
            var payload = JSON.createArrayNode();
            payload.addObject().put("source", "core").put("text", "已渲染");
            var blob = new ContentBlob(ContentBlob.Kind.PROMPT_SECTIONS, payload);
            String digest = store.put(blob);
            var old = OffsetDateTime.parse("2020-01-01T00:00:00Z");
            database.jdbc().sql("""
                    UPDATE content_blobs SET last_seen_at = :old WHERE sha256_hex = :digest
                    """).param("old", old).param("digest", digest).update();
            assertThat(store.put(blob)).isEqualTo(digest);
            assertThat(store.find(digest)).contains(blob);
            var seen = database.jdbc().sql("""
                    SELECT last_seen_at FROM content_blobs WHERE sha256_hex = :digest
                    """).param("digest", digest).query(OffsetDateTime.class).single();
            assertThat(seen.toInstant()).isAfter(Instant.parse("2020-01-01T00:00:00Z"));
            assertCode(() -> store.put(new ContentBlob(ContentBlob.Kind.TOOL_SCHEMAS, payload)), ErrorCode.E_RELATION);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM content_blobs").query(Integer.class).single()).isEqualTo(1);
        }
    }
}
