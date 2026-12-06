package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static com.company.hrms.astra.protocol.EventTypes.TOOL_RESULT;

final class ToolResults {
    private final Aes256Gcm cipher;

    ToolResults(Aes256Gcm cipher) {
        this.cipher = cipher;
    }

    void complete(SessionJournal.Batch batch, ToolExecution invocation, EffectRuntime.Execution execution) {
        var result = execution.result();
        boolean confidential = invocation.tool().definition().meta().sensitivity() == Sensitivity.L4;
        String summary = result.summaryText();
        var data = base(batch, invocation.toolUseId(), invocation.name());
        String reminder = null;
        if (!confidential && execution.outcome() == EffectRuntime.Outcome.OK) {
            String fingerprint = RepeatReminder.fingerprint(invocation, summary);
            data.put("resultFingerprint", fingerprint);
            reminder = RepeatReminder.reminder(batch.prior(), fingerprint);
        }
        data.put("summaryText", ToolOutputGuard.render(invocation.name(), summary, result.trust(), reminder));
        if (execution.outcome() == EffectRuntime.Outcome.UNKNOWN) {
            data.put("errorCode", ErrorCode.E_VERIFICATION_REQUIRED.name());
        }
        var details = result.uiDetails();
        byte[] encrypted = details == null ? null : cipher.encrypt(JcsCanonicalizer.canonicalize(details),
                aad(batch.state().sessionKey(), batch.nextSeq()));
        append(batch, new SessionJournal.Body(TOOL_RESULT, data, Origin.TOOL, result.trust()), encrypted);
    }

    static void reject(SessionJournal.Batch batch, ModelToolCall call, ErrorCode code, String text) {
        var data = base(batch, call.toolUseId(), call.name()).put("errorCode", code.name())
                .put("summaryText", text).put("skipped", true);
        append(batch, new SessionJournal.Body(TOOL_RESULT, data, Origin.SYSTEM, Trust.TRUSTED), null);
    }

    static void disclose(SessionJournal.Batch batch, ModelToolCall call, Disclosure.Result result) {
        var data = base(batch, call.toolUseId(), call.name()).put("summaryText", result.summary())
                .put(result.field(), result.value());
        append(batch, new SessionJournal.Body(TOOL_RESULT, data, Origin.SYSTEM, Trust.TRUSTED), null);
    }

    static byte[] aad(String sessionKey, long seq) {
        // 将密文固定到会话及事件位置，移到别的事件时认证必然失败。
        return JcsCanonicalizer.canonicalize(CoreJson.JSON.createArrayNode().add(sessionKey).add(seq));
    }

    private static ObjectNode base(SessionJournal.Batch batch, String id, String name) {
        return CoreJson.object().put("turn", batch.state().openTurn().number()).put("toolUseId", id).put("toolName", name);
    }

    private static void append(SessionJournal.Batch batch, SessionJournal.Body body, byte[] encrypted) {
        batch.add(body, null, null, encrypted);
        ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
    }
}
