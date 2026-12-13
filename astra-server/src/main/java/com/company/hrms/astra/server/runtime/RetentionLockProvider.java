package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.support.StorageAccessor;
import net.javacrumbs.shedlock.support.StorageBasedLockProvider;
import org.springframework.dao.DuplicateKeyException;

import java.util.UUID;

/** 通过 ShedLock 的存储接口接入 GaussDB 时钟。每个副本持有独立标识，可并发竞争同名任务。 */
public final class RetentionLockProvider extends StorageBasedLockProvider {
    public RetentionLockProvider(RetentionMapper mapper, String pod) {
        super(new Accessor(mapper, pod + "-" + UUID.randomUUID()));
    }

    private record Accessor(RetentionMapper mapper, String owner) implements StorageAccessor {
        @Override
        public boolean insertRecord(LockConfiguration lock) {
            try {
                return mapper.insertLock(lock.getName(), owner, lock.getLockAtMostFor().toMillis()) == 1;
            } catch (DuplicateKeyException concurrentCreation) {
                // 首次调度时其他副本已建行，交回 ShedLock 按到期时间竞争。
                return false;
            }
        }

        @Override
        public boolean updateRecord(LockConfiguration lock) {
            return mapper.acquireLock(lock.getName(), owner, lock.getLockAtMostFor().toMillis()) == 1;
        }

        @Override
        public void unlock(LockConfiguration lock) {
            // 锁已过期且被别的副本接管时，旧持有者不能缩短新租期。
            mapper.releaseLock(lock.getName(), owner, lock.getLockAtLeastFor().toMillis());
        }
    }
}
