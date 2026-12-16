package com.company.hrms.astra.store.db;

import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.ledger.PreparedAppend;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.db.mapper.AdminReportMapper;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.company.hrms.astra.store.db.mapper.DecisionIndexMapper;
import com.company.hrms.astra.store.db.mapper.EventMapper;
import com.company.hrms.astra.store.db.mapper.InboxCommandMapper;
import com.company.hrms.astra.store.db.mapper.RegisterMapper;
import org.springframework.dao.DuplicateKeyException;
import com.company.hrms.astra.store.db.notify.DbNotifications;
import com.company.hrms.astra.store.db.mapper.SessionMapper;
import com.company.hrms.astra.store.db.mapper.WriterLeaseMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;

/** GaussDB 账本，读写句柄可并发共享，追加时锁定会话行并在同一事务发布事件、寄存器、审批及链头。 */
public final class DbEventStore implements EventStore {
    public static final String HEAD_MOVED = "ledgerHeadMoved";

    private final SqlSessionTemplate sqlSession;
    private final PlatformTransactionManager manager;
    private final WriterLeaseMapper leases;
    private final WriterLease lease;
    private final DbEventStore coordinator;
    private final DbSessionRows sessions;
    private final DbEventRows events;
    private final DailyUsage usage;
    private final DbRegisterRows registers;
    private final DbDecisionRows decisions;
    private final DbNotifications notifications;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public DbEventStore(SqlSessionTemplate sqlSession, PlatformTransactionManager manager, DbNotifications signals) {
        this(sqlSession, manager, null, null, signals);
    }

    private DbEventStore(SqlSessionTemplate sqlSession, PlatformTransactionManager manager, WriterLease lease, DbEventStore coordinator, DbNotifications signals) {
        this.sqlSession = sqlSession;
        this.manager = manager;
        this.lease = lease;
        this.coordinator = coordinator == null ? this : coordinator;
        leases = sqlSession.getMapper(WriterLeaseMapper.class);
        sessions = new DbSessionRows(sqlSession.getMapper(SessionMapper.class));
        events = new DbEventRows(sqlSession.getMapper(EventMapper.class), sqlSession.getMapper(InboxCommandMapper.class));
        usage = new DailyUsage(sqlSession.getMapper(AdminReportMapper.class), manager);
        registers = new DbRegisterRows(sqlSession.getMapper(RegisterMapper.class));
        decisions = new DbDecisionRows(sqlSession.getMapper(DecisionIndexMapper.class),
                new DbReconciliationAudit(sqlSession.getMapper(ApprovalMapper.class)));
        notifications = signals;
        write = new TransactionTemplate(manager);
        read = new TransactionTemplate(manager);
        // REPEATABLE_READ 让链头、事件和寄存器来自同一数据库快照。
        read.setReadOnly(true);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /** 新会话尚未提交，只有创建事务能看见首事件和后续预演。严禁将此句柄用于已发布会话。 */
    public DbEventStore forCreationTransaction() {
        var handle = new DbEventStore(sqlSession, manager, null, coordinator, notifications);
        handle.read.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        handle.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        return handle;
    }

    /** 返回绑定已取得的租约令牌的写入句柄，续期沿用同一代际。 */
    public DbEventStore withLease(WriterLease lease) {
        return new DbEventStore(sqlSession, manager, Objects.requireNonNull(lease), coordinator, notifications);
    }

    @Override
    public EventStore writingCoordinator() {
        return coordinator;
    }

    @Override
    public LedgerSnapshot load(String sessionKey) {
        return Objects.requireNonNull(read.execute(status -> sessions.load(sessionKey)
                .map(row -> restore(sessionKey, row)).orElseGet(() -> LedgerSnapshot.empty(sessionKey))));
    }

    @Override
    public LedgerSnapshot append(AppendBatch batch) {
        try {
            return Objects.requireNonNull(write.execute(status -> appendLocked(batch)));
        } catch (DuplicateKeyException duplicate) {
            throw new AstraException(ErrorCode.E_RELATION, "会话、命令或审批标识已存在", Map.of(), duplicate);
        }
    }

    private LedgerSnapshot appendLocked(AppendBatch batch) {
        String key = batch.sessionKey();
        var head = sessions.lock(key);
        if (lease != null) {
            DbWriterLeases.lockAndValidate(leases, key, lease);
        }
        var locked = head.orElseGet(() -> create(batch));
        DbValues.require(DbValues.ACTIVE_SESSION.equals(locked.status()), "会话不可写");
        if (locked.head().seq() != batch.expectedSeq()) {
            throw new AstraException(ErrorCode.E_RELATION, "预期链头已变化", Map.of(HEAD_MOVED, true));
        }
        var previous = restore(key, locked);
        var prepared = PreparedAppend.prepare(previous.state(), previous.head(), batch);

        // 数据库投影均在预演成功后写入。任一步失败即回滚同批事件和链头。
        prepared.rows().forEach(events::append);
        for (var row : prepared.rows()) {
            usage.add(locked, row.event());
        }
        registers.sync(previous.state(), prepared.state());
        boolean approvalsChanged = decisions.sync(previous.state(), prepared.state());
        sessions.advance(locked, prepared);
        var rows = new ArrayList<>(previous.events());
        rows.addAll(prepared.rows());
        var result = new LedgerSnapshot(prepared.state(), prepared.head(), rows);
        // 只在数据库事务提交后分发信号，订阅者读取到的状态与链头始终一致。
        notifications.committed(key);
        if (lease == null && batch.expectedSeq() > 0) {
            notifications.wake(key);
        }
        if (approvalsChanged) {
            notifications.approvalsChanged();
        }
        // 长批次若耗尽租期，同事务回滚；行锁阻止其他持有者在提交前抢占。
        if (lease != null) {
            DbWriterLeases.lockAndValidate(leases, key, lease);
        }
        return result;
    }

    private SessionMapper.SessionRow create(AppendBatch batch) {
        var empty = LedgerSnapshot.empty(batch.sessionKey());
        var prepared = PreparedAppend.prepare(empty.state(), empty.head(), batch);
        sessions.create(prepared.rows().get(0).event());
        // 新会话也走相同的锁定与链头校验路径。
        return sessions.lock(batch.sessionKey()).orElseThrow();
    }

    private LedgerSnapshot restore(String key, SessionMapper.SessionRow row) {
        return LedgerSnapshot.restore(key, row.head(), events.load(key), registers.load(key));
    }
}
