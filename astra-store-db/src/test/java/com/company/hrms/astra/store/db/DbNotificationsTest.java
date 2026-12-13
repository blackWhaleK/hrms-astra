package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.notify.DbNotifications;
import org.junit.jupiter.api.Test;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class DbNotificationsTest {
    @Test
    void publishesOnlyAfterCommitAndDiscardsRolledBackSignals() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var sent = new ArrayList<DbNotifications.Signal>();
            context.addApplicationListener(event -> {
                if (event instanceof PayloadApplicationEvent<?> envelope
                        && envelope.getPayload() instanceof DbNotifications.Outbound outbound) {
                    sent.add(outbound.signal());
                }
            });
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var notifications = context.getBean(DbNotifications.class);
            tx.executeWithoutResult(status -> {
                notifications.approvalsChanged();
                status.setRollbackOnly();
            });
            tx.executeWithoutResult(status -> {
                notifications.wake("session");
                assertThat(sent).isEmpty();
            });
            assertThat(sent).containsExactly(new DbNotifications.Signal(DbNotifications.Kind.WAKE, "session", null));
        }
    }
}
