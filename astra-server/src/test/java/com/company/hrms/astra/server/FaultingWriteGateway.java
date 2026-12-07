package com.company.hrms.astra.server;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Bean;

import java.net.SocketTimeoutException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

final class FaultingWriteGateway implements HrmsGateway {
    enum Mode { HEALTHY, LOST_BEFORE_COMMIT, TIMEOUT_AFTER_COMMIT, LOOKUP_UNAVAILABLE, CRASH_AFTER_COMMIT }

    final List<WriteRequest> writes = new CopyOnWriteArrayList<>();
    final List<ReceiptLookup> lookups = new CopyOnWriteArrayList<>();
    final CountDownLatch crashed = new CountDownLatch(1);
    private final MockHrmsGateway delegate;
    volatile Mode mode = Mode.HEALTHY;

    private FaultingWriteGateway(MockHrmsGateway delegate) {
        this.delegate = delegate;
    }

    @Override public Optional<Identity> getIdentity(String rlzyId) { return delegate.getIdentity(rlzyId); }
    @Override public Set<String> listSubordinateRlzyIds(String rlzyId) { return delegate.listSubordinateRlzyIds(rlzyId); }
    @Override public DataScope.DeptSet hrbpScope(String rlzyId) { return delegate.hrbpScope(rlzyId); }
    @Override public JsonNode read(ReadRequest request) { return delegate.read(request); }

    @Override
    public WriteReceipt write(WriteRequest request) {
        writes.add(request);
        Mode fault = mode;
        if (fault == Mode.LOST_BEFORE_COMMIT) {
            throw disconnected();
        }
        var receipt = delegate.write(request);
        if (fault == Mode.CRASH_AFTER_COMMIT) {
            crashed.countDown();
            throw new SimulatedCrash();
        }
        if (fault != Mode.HEALTHY) {
            throw disconnected();
        }
        return receipt;
    }

    @Override
    public Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup) {
        lookups.add(lookup);
        if (mode == Mode.LOOKUP_UNAVAILABLE) {
            throw disconnected();
        }
        return delegate.findReceiptByIdempotencyKey(lookup);
    }

    private static IllegalStateException disconnected() {
        return new IllegalStateException("模拟下游连接中断", new SocketTimeoutException("故障注入"));
    }

    private static final class SimulatedCrash extends Error {
        private static final long serialVersionUID = 1L;
    }

    static class Beans {
        @Bean
        FaultingWriteGateway faultingGateway(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data) {
            return new FaultingWriteGateway(new MockHrmsGateway(organization, data, Clock.systemUTC(),
                    Set.of("RL000001", "RL000010")));
        }
    }
}
