package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Objects;

/** 计算 ANCHOR 和 CHAIN 的事件摘要，整段账本的顺序与一致性由账本模块校验。 */
public final class LedgerHashChain {

    public static final String ALGORITHM = "astra-ledger-jcs-sha256-v1";

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private LedgerHashChain() {
    }

    public static String anchorDigest(Event event, long legacyThroughSeq, byte[] encryptedUiDetails) {
        Objects.requireNonNull(event, "event");
        requireIntegrity(legacyThroughSeq == event.seq() - 1, event, "锚点必须紧接历史前缀");
        ObjectNode envelope = envelope(event, encryptedUiDetails);
        // 0 表示没有历史前缀。锚点写入前缀边界，使保护起点也参与摘要。
        envelope.put("legacyThroughSeq", legacyThroughSeq);
        return digest(event, envelope);
    }

    public static String chainDigest(Event event, String previousDigest, byte[] encryptedUiDetails) {
        Objects.requireNonNull(event, "event");
        requireIntegrity(event.seq() > 1, event, "首个事件必须使用锚点");
        requireIntegrity(Sha256.isValidHex(previousDigest), event, "前序事件摘要格式无效");
        ObjectNode envelope = envelope(event, encryptedUiDetails);
        envelope.put("previousDigest", previousDigest);
        return digest(event, envelope);
    }

    private static ObjectNode envelope(Event event, byte[] encryptedUiDetails) {
        requireIntegrity(event.seq() <= JcsNumber.MAX_SAFE_INTEGER, event, "事件序号超出 JCS 安全整数范围");
        requireIntegrity(!event.hasUiDetails() || encryptedUiDetails != null, event, "敏感明细须先加密再计算摘要");
        requireIntegrity(encryptedUiDetails == null || encryptedUiDetails.length > 0, event, "敏感明细密文为空");

        // 显式固定入链字段，避免通用序列化配置改变哈希或引入薪酬明文。
        ObjectNode payload = projectEvent(event);
        String detailsDigest = encryptedUiDetails == null ? null : Sha256.hex(encryptedUiDetails);
        payload.put("uiDetailsDigest", detailsDigest);

        ObjectNode envelope = NODES.objectNode();
        envelope.put("algorithm", ALGORITHM);
        envelope.put("sessionKey", event.sessionKey());
        envelope.set("event", payload);
        return envelope;
    }

    private static ObjectNode projectEvent(Event event) {
        ObjectNode payload = NODES.objectNode();
        payload.put("sessionKey", event.sessionKey());
        payload.put("seq", event.seq());
        payload.put("type", event.type());
        payload.put("lane", event.lane());
        payload.put("origin", event.origin().name());
        payload.put("trust", event.trust().name());
        payload.put("register", event.register());
        payload.put("registerKey", event.registerKey());
        ArrayNode sources = payload.putArray("sourceEventSeqs");
        for (long source : event.sourceEventSeqs()) {
            requireIntegrity(source <= JcsNumber.MAX_SAFE_INTEGER, event, "来源事件序号超出 JCS 安全整数范围");
            sources.add(source);
        }
        payload.put("ignorable", event.ignorable());
        payload.set("data", event.data());
        payload.set("actor", projectActor(event.actor()));
        payload.put("at", event.at().toString());
        return payload;
    }

    private static ObjectNode projectActor(Actor actor) {
        ObjectNode payload = NODES.objectNode();
        payload.put("rlzy_id", actor.rlzyId());
        payload.put("name", actor.name());
        payload.put("deptId", actor.deptId());
        payload.put("deptName", actor.deptName());
        ArrayNode roles = payload.putArray("roles");
        actor.roles().forEach(roles::add);
        return payload;
    }

    private static String digest(Event event, ObjectNode envelope) {
        try {
            return Sha256.hex(JcsCanonicalizer.canonicalize(envelope));
        } catch (AstraException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "账本事件无法进行 JCS 规范化",
                    Map.of("seq", event.seq()), cause);
        }
    }

    private static void requireIntegrity(boolean valid, Event event, String message) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, message, Map.of("seq", event.seq()));
        }
    }
}
