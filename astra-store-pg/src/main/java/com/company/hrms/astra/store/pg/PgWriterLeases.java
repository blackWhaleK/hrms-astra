package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.company.hrms.astra.store.pg.mapper.WriterLeaseMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import static com.company.hrms.astra.store.pg.PgValues.require;

/** 可并发共享的 PostgreSQL 写租约管理器，由数据库时钟和代际约束写权限。 */
public final class PgWriterLeases {
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(30);
    public static final Duration RENEW_INTERVAL = Duration.ofSeconds(10);

    private final SessionMapper sessions;
    private final WriterLeaseMapper leases;
    private final TransactionTemplate transaction;

    public PgWriterLeases(SessionMapper sessions, WriterLeaseMapper leases, PlatformTransactionManager manager) {
        this.sessions = sessions;
        this.leases = leases;
        transaction = new TransactionTemplate(manager);
    }

    public Optional<WriterLease> tryAcquire(String sessionKey, String holderPod) {
        return tryAcquire(sessionKey, holderPod, DEFAULT_TTL);
    }

    public Optional<WriterLease> tryAcquire(String sessionKey, String holderPod, Duration ttl) {
        require(sessionKey != null && !sessionKey.isBlank() && holderPod != null && !holderPod.isBlank(), "租约键无效");
        long millis = ttlMillis(ttl);
        return Objects.requireNonNull(transaction.execute(status -> {
            // 和账本追加统一先锁会话，再锁租约，避免抢占与写入形成环形等待。
            var session = sessions.lock(sessionKey);
            if (session.isEmpty() || !PgValues.ACTIVE_SESSION.equals(session.get().status())) {
                return Optional.empty();
            }
            return leases.acquire(sessionKey, holderPod, millis);
        }));
    }

    public Optional<WriterLease> renew(WriterLease lease) {
        return renew(lease, DEFAULT_TTL);
    }

    public Optional<WriterLease> renew(WriterLease lease, Duration ttl) {
        return leases.renew(Objects.requireNonNull(lease), ttlMillis(ttl));
    }

    public boolean release(WriterLease lease) {
        // 保留代际，使同一 Pod 重新取得租约时也能拒绝旧令牌。
        return leases.release(Objects.requireNonNull(lease)) == 1;
    }

    static void lockAndValidate(WriterLeaseMapper leases, String sessionKey, WriterLease lease) {
        if (!sessionKey.equals(lease.sessionKey()) || !leases.lockAndCheck(lease)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "会话写租约过期、持有者或代际不匹配");
        }
    }

    private static long ttlMillis(Duration ttl) {
        require(ttl != null && !ttl.isNegative() && ttl.toMillis() > 0, "租约期限至少为 1 毫秒");
        return ttl.toMillis();
    }
}
