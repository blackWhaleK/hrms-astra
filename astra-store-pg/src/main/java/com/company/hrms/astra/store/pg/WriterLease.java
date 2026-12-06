package com.company.hrms.astra.store.pg;

import java.time.Instant;

/** 会话写租约的不可变令牌，代际用于拒绝同一持有者的陈旧执行。 */
public record WriterLease(String sessionKey, String holderPod, long generation, Instant expiresAt) {
    public WriterLease {
        PgValues.require(sessionKey != null && !sessionKey.isBlank(), "租约会话缺失");
        PgValues.require(holderPod != null && !holderPod.isBlank(), "租约持有者缺失");
        PgValues.require(generation > 0 && expiresAt != null, "租约代际或有效期无效");
    }
}
