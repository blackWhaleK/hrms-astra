package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.LedgerHashChain;
import com.company.hrms.astra.protocol.Sha256;

import java.util.List;

import static com.company.hrms.astra.ledger.LedgerFields.integrity;

/** 验证从首锚点开始的完整会话链。任一异常均以 E_LEDGER_INTEGRITY 和事件序号报告。 */
public final class LedgerIntegrityVerifier {

    private LedgerIntegrityVerifier() {
    }

    public static LedgerHead verify(String sessionKey, List<StoredEvent> rows) {
        integrity(sessionKey != null && !sessionKey.isBlank() && rows != null, 0, "校验会话或账本行缺失");
        LedgerHead head = LedgerHead.empty();
        for (StoredEvent row : rows) {
            head = verifyRow(sessionKey, head, row);
        }
        return head;
    }

    public static LedgerHead verify(String sessionKey, List<StoredEvent> rows, LedgerHead expectedHead) {
        LedgerHead computed = verify(sessionKey, rows);
        integrity(expectedHead != null && computed.seq() == expectedHead.seq()
                        && sameOptionalDigest(computed.digest(), expectedHead.digest()),
                computed.seq(), "账本链头与会话索引不一致");
        return computed;
    }

    private static LedgerHead verifyRow(String sessionKey, LedgerHead head, StoredEvent row) {
        long nextSeq = head.seq() + 1;
        integrity(row != null && row.integrity() != null, nextSeq, "账本行或完整性元数据缺失");
        var event = row.event();
        var metadata = row.integrity();
        integrity(event.seq() == nextSeq && sessionKey.equals(event.sessionKey()), nextSeq, "账本跳号或会话不匹配");
        byte[] ciphertext = row.detailsEnc();
        String detailsDigest = ciphertext == null ? null : Sha256.hex(ciphertext);
        integrity(sameOptionalDigest(detailsDigest, metadata.uiDetailsDigest()), nextSeq, "明细密文摘要不一致");

        // 只有首行可启用锚点，后续行必须绑定上一行已核验的摘要。
        boolean anchor = nextSeq == 1;
        integrity(metadata.mode() == (anchor ? StoredEvent.Mode.ANCHOR : StoredEvent.Mode.CHAIN)
                        && sameOptionalDigest(head.digest(), metadata.previousDigest()),
                nextSeq, "锚点模式错误或哈希链未衔接");
        String digest = anchor ? LedgerHashChain.anchorDigest(event, 0, ciphertext)
                : LedgerHashChain.chainDigest(event, head.digest(), ciphertext);
        integrity(Sha256.constantTimeEquals(digest, metadata.digest()), nextSeq, "账本事件摘要不一致");
        return new LedgerHead(nextSeq, digest);
    }

    private static boolean sameOptionalDigest(String expected, String actual) {
        return expected == null ? actual == null : Sha256.constantTimeEquals(expected, actual);
    }
}
