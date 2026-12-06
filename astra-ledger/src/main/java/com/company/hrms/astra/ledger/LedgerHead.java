package com.company.hrms.astra.ledger;

/** 会话主表中独立保存的链头，恢复时用于发现末尾事件丢失。 */
public record LedgerHead(long seq, String digest) {

    public static LedgerHead empty() {
        return new LedgerHead(0, null);
    }
}
