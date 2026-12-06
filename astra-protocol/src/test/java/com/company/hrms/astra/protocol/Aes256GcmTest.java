package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.crypto.AEADBadTagException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Aes256GcmTest {

    private static final byte[] AAD = "session_01:1".getBytes(UTF_8);
    private static final byte[] PAYLOAD = "{\"金额\":5000}".getBytes(UTF_8);

    @Test
    void decryptsGcmSpecificationVector() {
        byte[] ciphertext = HexFormat.of().parseHex(
                "000000000000000000000000cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919");

        assertThat(new Aes256Gcm(new byte[32]).decrypt(ciphertext, new byte[0])).containsExactly(new byte[16]);
    }

    @Test
    void reusesTheKeyWithFreshNoncesAndSupportsEmptyPlaintext() {
        byte[] key = new byte[32];
        Aes256Gcm crypto = new Aes256Gcm(key);
        Aes256Gcm receiver = Aes256Gcm.fromBase64(Base64.getEncoder().encodeToString(key));
        Arrays.fill(key, (byte) 1);

        byte[] first = crypto.encrypt(PAYLOAD, AAD);
        byte[] second = crypto.encrypt(PAYLOAD, AAD);

        assertThat(Arrays.copyOf(first, 12)).isNotEqualTo(Arrays.copyOf(second, 12));
        assertThat(first).hasSize(12 + PAYLOAD.length + 16);
        assertThat(receiver.decrypt(first, AAD)).containsExactly(PAYLOAD);
        assertThat(receiver.decrypt(second, AAD)).containsExactly(PAYLOAD);
        assertThat(receiver.decrypt(crypto.encrypt(new byte[0], AAD), AAD)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 12, 35})
    void rejectsChangesToNonceCiphertextAndAuthenticationTag(int index) {
        Aes256Gcm crypto = new Aes256Gcm(new byte[32]);
        byte[] tampered = crypto.encrypt(PAYLOAD, AAD);
        tampered[index] ^= 1;

        assertAuthenticationFailure(() -> crypto.decrypt(tampered, AAD));
    }

    @Test
    void rejectsWrongKeyAndAssociatedData() {
        Aes256Gcm crypto = new Aes256Gcm(new byte[32]);
        byte[] ciphertext = crypto.encrypt(PAYLOAD, AAD);
        byte[] wrongKey = new byte[32];
        wrongKey[0] = 1;

        assertAuthenticationFailure(() -> new Aes256Gcm(wrongKey).decrypt(ciphertext, AAD));
        assertAuthenticationFailure(() -> crypto.decrypt(ciphertext, "session_02:1".getBytes(UTF_8)));
    }

    @Test
    void rejectsInvalidKeyAndTruncatedEnvelope() {
        assertFailure(() -> new Aes256Gcm(new byte[16]), ErrorCode.E_RELATION);
        assertFailure(() -> Aes256Gcm.fromBase64("!!!"), ErrorCode.E_RELATION);
        Aes256Gcm crypto = new Aes256Gcm(new byte[32]);
        assertFailure(() -> crypto.decrypt(new byte[27], AAD), ErrorCode.E_LEDGER_INTEGRITY);
        assertFailure(() -> crypto.encrypt(PAYLOAD, null), ErrorCode.E_RELATION);
    }

    @Test
    void canHashEncryptedEventAndDecryptOnlyWithItsAssociatedData() {
        var nodes = JsonNodeFactory.instance;
        Aes256Gcm crypto = new Aes256Gcm(new byte[32]);
        Actor actor = new Actor("RL000001", "测试员工", null, null, List.of("EMPLOYEE"));
        Event event = new Event("session_01", 1, EventTypes.TOOL_RESULT, Event.MAIN_LANE, Origin.TOOL,
                Trust.UNTRUSTED, null, null, List.of(), false, nodes.objectNode(),
                nodes.objectNode().put("金额", 5000), actor, Instant.EPOCH);
        byte[] plaintext = JcsCanonicalizer.canonicalize(event.uiDetails());
        byte[] ciphertext = crypto.encrypt(plaintext, AAD);
        String digest = LedgerHashChain.anchorDigest(event, 0, ciphertext);

        assertThat(crypto.decrypt(ciphertext, AAD)).containsExactly(plaintext);
        ciphertext[ciphertext.length - 1] ^= 1;
        assertThat(LedgerHashChain.anchorDigest(event, 0, ciphertext)).isNotEqualTo(digest);
        assertAuthenticationFailure(() -> crypto.decrypt(ciphertext, AAD));
    }

    private static void assertAuthenticationFailure(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ErrorCode.E_LEDGER_INTEGRITY);
            assertThat(failure.getCause()).isInstanceOf(AEADBadTagException.class);
        });
    }

    private static void assertFailure(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                failure -> assertThat(failure.code()).isEqualTo(expected));
    }
}
