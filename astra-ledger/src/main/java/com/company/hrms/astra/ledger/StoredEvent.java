package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.LedgerHashChain;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.annotation.JsonIgnore;

/** 可持久化事件行，工资明细仅以认证密文和密文摘要存在。 */
public record StoredEvent(Event event, @JsonIgnore byte[] detailsEnc, Integrity integrity) {

    public StoredEvent {
        LedgerFields.integrity(event != null, 0, "账本行缺少事件");
        LedgerFields.integrity(event.uiDetails() == null, event.seq(), "持久化事件禁止携带明文界面明细");
        detailsEnc = detailsEnc == null ? null : detailsEnc.clone();
    }

    @Override
    public byte[] detailsEnc() {
        return detailsEnc == null ? null : detailsEnc.clone();
    }

    public boolean hasEncryptedDetails() {
        return detailsEnc != null;
    }

    static StoredEvent from(Event event, byte[] ciphertext, LedgerHead head) {
        boolean anchor = head.seq() == 0;
        String digest = anchor ? LedgerHashChain.anchorDigest(event, 0, ciphertext)
                : LedgerHashChain.chainDigest(event, head.digest(), ciphertext);
        String detailsDigest = ciphertext == null ? null : Sha256.hex(ciphertext);
        Mode mode = anchor ? Mode.ANCHOR : Mode.CHAIN;
        return new StoredEvent(withoutDetails(event), ciphertext, new Integrity(mode, head.digest(), digest, detailsDigest));
    }

    private static Event withoutDetails(Event event) {
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(), event.trust(),
                event.register(), event.registerKey(), event.sourceEventSeqs(), event.ignorable(), event.data(),
                null, event.actor(), event.at());
    }

    /** 与 events 表一致的链模式。首个保护事件是锚点。 */
    public enum Mode {
        ANCHOR,
        CHAIN
    }

    /** 账本行的链元数据，明细摘要独立存放以便恢复校验。 */
    public record Integrity(Mode mode, String previousDigest, String digest, String uiDetailsDigest) {
    }
}
