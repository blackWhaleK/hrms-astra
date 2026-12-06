package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Sha256;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.company.hrms.astra.ledger.EventStoreTest.*;
import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.protocol.EventTypes.USER_MESSAGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerIntegrityVerifierTest {

    @Test
    void verifiesAnchorAndChainAndDetectsTruncationAgainstStoredHead() {
        var snapshot = securedChain();
        var rows = snapshot.events();

        assertThat(rows.get(0).integrity().mode()).isEqualTo(StoredEvent.Mode.ANCHOR);
        assertThat(rows.get(0).integrity().previousDigest()).isNull();
        assertThat(rows.get(1).integrity().mode()).isEqualTo(StoredEvent.Mode.CHAIN);
        assertThat(LedgerIntegrityVerifier.verify(KEY, rows, snapshot.head())).isEqualTo(snapshot.head());
        assertIntegrity(() -> LedgerIntegrityVerifier.verify(KEY, rows.subList(0, 1), snapshot.head()), 1);
        assertIntegrity(() -> LedgerIntegrityVerifier.verify("wrong-session", rows), 1);
    }

    @Test
    void rejectsChangedPayloadSequenceModeAndPredecessor() {
        var rows = securedChain().events();
        var first = rows.get(0);
        var second = rows.get(1);
        var metadata = second.integrity();

        assertRejected(first, new StoredEvent(event(2, USER_MESSAGE, json().put("text", "改写")),
                second.detailsEnc(), metadata));
        assertRejected(first, new StoredEvent(event(3, USER_MESSAGE, second.event().data()),
                second.detailsEnc(), metadata));
        assertRejected(first, changed(second, new StoredEvent.Integrity(StoredEvent.Mode.ANCHOR,
                null, metadata.digest(), metadata.uiDetailsDigest())));
        assertRejected(first, changed(second, new StoredEvent.Integrity(StoredEvent.Mode.CHAIN,
                "0".repeat(64), metadata.digest(), metadata.uiDetailsDigest())));
        assertRejected(first, changed(second, new StoredEvent.Integrity(StoredEvent.Mode.CHAIN,
                metadata.previousDigest(), "g".repeat(64), metadata.uiDetailsDigest())));
        assertIntegrity(() -> LedgerIntegrityVerifier.verify(KEY, List.of(changed(first, null), second)), 1);
    }

    @Test
    void checksCiphertextAndDetectsRecomputedDetailsDigest() {
        var snapshot = securedChain();
        var first = snapshot.events().get(0);
        var second = snapshot.events().get(1);
        var metadata = second.integrity();
        var changed = second.detailsEnc();
        changed[0] ^= 1;
        assertRejected(first, new StoredEvent(second.event(), changed, metadata));
        assertRejected(first, new StoredEvent(second.event(), null, metadata));

        var rehashed = new StoredEvent.Integrity(metadata.mode(), metadata.previousDigest(), metadata.digest(),
                Sha256.hex(changed));
        assertRejected(first, new StoredEvent(second.event(), changed, rehashed));
    }

    private static LedgerSnapshot securedChain() {
        var input = new EventStore.PendingEvent(event(2, USER_MESSAGE, json().put("text", "查薪酬")),
                new byte[]{1, 2, 3});
        return new InMemoryEventStore().append(batch(0, pending(start()), input));
    }

    private static StoredEvent changed(StoredEvent row, StoredEvent.Integrity metadata) {
        return new StoredEvent(row.event(), row.detailsEnc(), metadata);
    }

    private static void assertRejected(StoredEvent first, StoredEvent second) {
        assertIntegrity(() -> LedgerIntegrityVerifier.verify(KEY, List.of(first, second)), 2);
    }

    static void assertIntegrity(Runnable action, long seq) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class, error -> {
            assertThat(error.code()).isEqualTo(ErrorCode.E_LEDGER_INTEGRITY);
            assertThat(error.detail()).containsEntry("seq", seq);
        });
    }
}
