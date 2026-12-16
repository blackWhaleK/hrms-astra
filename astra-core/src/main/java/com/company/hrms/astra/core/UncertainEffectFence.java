package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

import static com.company.hrms.astra.protocol.EventTypes.UNCERTAIN_EFFECT_FENCE;

final class UncertainEffectFence {
    private UncertainEffectFence() {
    }

    static boolean blocked(LedgerState state, ToolExecution invocation) {
        var cell = state.registers().get(new RegisterCell.Key(UNCERTAIN_EFFECT_FENCE, key(invocation)));
        return cell != null && cell.value().path("pending").asBoolean();
    }

    static void lock(SessionJournal.Batch batch, ToolExecution invocation, String effectId, String decisionId) {
        var data = CoreJson.object().put("pending", true).put("effectId", effectId).put("decisionId", decisionId)
                .put("toolName", invocation.name()).put("argsHash", invocation.target().argsHash())
                .put("target_rlzy_id", invocation.target().rlzyId());
        var verifiers = data.putArray("verifiesTools");
        invocation.tool().definition().meta().verifiesTools().forEach(verifiers::add);
        write(batch, key(invocation), data);
    }

    static void verify(SessionJournal.Batch batch, ToolExecution invocation) {
        for (var entry : batch.state().registers().entrySet()) {
            if (active(entry) && matchesVerifier(entry.getValue().value(), invocation)) {
                clear(batch, entry.getKey().registerKey(), entry.getValue().value(), "read-verification");
            }
        }
    }

    static void reconcile(SessionJournal.Batch batch, String decisionId) {
        for (var entry : batch.state().registers().entrySet()) {
            if (active(entry) && entry.getValue().value().path("decisionId").asText().equals(decisionId)) {
                clear(batch, entry.getKey().registerKey(), entry.getValue().value(), "manual-reconciliation");
                return;
            }
        }
        throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "对应的未知结果围栏已解除");
    }

    private static boolean matchesVerifier(JsonNode data, ToolExecution invocation) {
        if (!data.path("target_rlzy_id").asText().equals(invocation.target().rlzyId())) {
            return false;
        }
        for (JsonNode verifier : data.path("verifiesTools")) {
            if (invocation.name().equals(verifier.textValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean active(Map.Entry<RegisterCell.Key, RegisterCell> entry) {
        return UNCERTAIN_EFFECT_FENCE.equals(entry.getKey().register()) && entry.getValue().value().path("pending").asBoolean();
    }

    private static void clear(SessionJournal.Batch batch, String key, JsonNode data, String reason) {
        write(batch, key, CoreJson.object().put("pending", false).put("effectId", data.path("effectId").asText())
                .put("decisionId", data.path("decisionId").asText()).put("reason", reason));
    }

    private static void write(SessionJournal.Batch batch, String key, JsonNode data) {
        batch.register(UNCERTAIN_EFFECT_FENCE, new SessionJournal.Register(UNCERTAIN_EFFECT_FENCE, key), data);
    }

    private static String key(ToolExecution invocation) {
        return key(invocation.name(), invocation.target().argsHash());
    }

    static String key(String name, String argsHash) {
        return Sha256.hex(JcsCanonicalizer.canonicalize(CoreJson.JSON.createArrayNode().add(name).add(argsHash)));
    }
}
