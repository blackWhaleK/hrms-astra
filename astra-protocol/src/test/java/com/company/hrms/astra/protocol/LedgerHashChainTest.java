package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerHashChainTest {

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final String ANCHOR = "4471abb6b26605fbf82ac61b07f6d9bce2ff2cac27be8f70c37568f0062876cc";
    private static final String CHAIN = "f7c70337e0c911585bd46298c5161718f8dad0f0b6ddd8a97bcc2f5eebd1b008";

    @Test
    void sha256MatchesKnownDigest() {
        assertThat(Sha256.hex("abc".getBytes(UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void comparesOnlyCanonicalSha256Digests() {
        assertThat(Sha256.isValidHex(ANCHOR)).isTrue();
        assertThat(Sha256.constantTimeEquals(ANCHOR, new String(ANCHOR.toCharArray()))).isTrue();
        assertThat(Sha256.constantTimeEquals(ANCHOR, "0" + ANCHOR.substring(1))).isFalse();
        assertThat(Sha256.constantTimeEquals(ANCHOR, ANCHOR.substring(0, 63) + "0")).isFalse();

        for (String invalid : new String[]{null, "", "a".repeat(63), "a".repeat(65),
                "F".repeat(64), "g".repeat(64), "０".repeat(64)}) {
            assertThat(Sha256.isValidHex(invalid)).isFalse();
            assertThat(Sha256.constantTimeEquals(ANCHOR, invalid)).isFalse();
            assertThat(Sha256.constantTimeEquals(invalid, invalid)).isFalse();
        }
    }

    @Test
    void fixesTheAnchorAndChainWireFormat() {
        Event first = event(1, NODES.objectNode().put("b", 2).put("a", 1), null);
        Event second = event(2, NODES.objectNode().put("a", 1).put("b", 2), null);

        assertThat(LedgerHashChain.anchorDigest(first, 0, null)).isEqualTo(ANCHOR);
        assertThat(LedgerHashChain.chainDigest(second, ANCHOR, new byte[]{1, 2, 3})).isEqualTo(CHAIN);
        assertThat(LedgerHashChain.anchorDigest(second, 1, null)).isNotEqualTo(ANCHOR);
    }

    @Test
    void detectsChangedPayloadPredecessorAndCiphertext() {
        Event original = event(2, NODES.objectNode().put("a", 1).put("b", 2), null);
        Event changed = event(2, NODES.objectNode().put("a", 1).put("b", 3), null);
        byte[] ciphertext = {1, 2, 3};

        assertThat(LedgerHashChain.chainDigest(changed, ANCHOR, ciphertext)).isNotEqualTo(CHAIN);
        assertThat(LedgerHashChain.chainDigest(original, "0".repeat(64), ciphertext)).isNotEqualTo(CHAIN);
        assertThat(LedgerHashChain.chainDigest(original, ANCHOR, new byte[]{1, 2, 4})).isNotEqualTo(CHAIN);
    }

    @Test
    void hashesEncryptedDetailsWithOrWithoutPlaintextPresent() {
        JsonNode payload = NODES.objectNode().put("a", 1).put("b", 2);
        Event original = event(2, payload, NODES.objectNode().put("amount", 5000));
        Event rehydrated = event(2, payload, null);

        assertThat(LedgerHashChain.chainDigest(original, ANCHOR, new byte[]{1, 2, 3}))
                .isEqualTo(LedgerHashChain.chainDigest(rehydrated, ANCHOR, new byte[]{1, 2, 3}))
                .isEqualTo(CHAIN);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(original, ANCHOR, null), 2);
    }

    @Test
    void rejectsInvalidSequenceAndHashInputs() {
        Event first = event(1, NODES.objectNode(), null);
        Event second = event(2, NODES.objectNode(), null);
        Event overflowing = event(1L << 53, NODES.objectNode(), null);
        Event nonFinite = event(2, NODES.numberNode(Double.POSITIVE_INFINITY), null);

        assertIntegrityFailure(() -> LedgerHashChain.anchorDigest(second, 0, null), 2);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(first, ANCHOR, null), 1);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(second, "f".repeat(63), null), 2);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(second, "F".repeat(64), null), 2);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(second, ANCHOR, new byte[0]), 2);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(overflowing, ANCHOR, null), 1L << 53);
        assertIntegrityFailure(() -> LedgerHashChain.chainDigest(nonFinite, ANCHOR, null), 2);
    }

    private static Event event(long seq, JsonNode payload, JsonNode details) {
        Actor actor = new Actor("RL000001", "测试员工", null, null, List.of("EMPLOYEE"));
        List<Long> sources = seq == 1 ? List.of() : List.of(1L);
        return new Event("session_01", seq, EventTypes.TOOL_RESULT, Event.MAIN_LANE, Origin.TOOL,
                Trust.UNTRUSTED, null, null, sources, false, payload, details, actor, Instant.EPOCH);
    }

    private static void assertIntegrityFailure(Runnable operation, long seq) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(AstraException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ErrorCode.E_LEDGER_INTEGRITY);
            assertThat(failure.detail()).containsEntry("seq", seq);
        });
    }
}
