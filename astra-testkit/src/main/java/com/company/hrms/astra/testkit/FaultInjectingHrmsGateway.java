package com.company.hrms.astra.testkit;

import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 内存网关替身，可模拟未知超时及提交后进程崩溃，并记录实际执行和查单。 */
public final class FaultInjectingHrmsGateway implements HrmsGateway {
    private final List<ReadRequest> reads = new ArrayList<>();
    private final List<WriteRequest> writes = new ArrayList<>();
    private final List<ReceiptLookup> lookups = new ArrayList<>();
    private final Map<ReceiptLookup, WriteReceipt> receipts = new HashMap<>();
    private Mode mode = Mode.SUCCESS;

    /** 写操作的故障注入位置。 */
    public enum Mode {
        SUCCESS,
        TIMEOUT_UNKNOWN,
        CRASH_AFTER_COMMIT
    }

    /** 模拟进程在下游提交后、账本结算前终止。 */
    public static final class SimulatedCrash extends Error {
        private static final long serialVersionUID = 1L;
    }

    public synchronized void mode(Mode mode) {
        this.mode = mode;
    }

    public synchronized List<ReadRequest> reads() {
        return List.copyOf(reads);
    }

    public synchronized List<WriteRequest> writes() {
        return List.copyOf(writes);
    }

    public synchronized List<ReceiptLookup> lookups() {
        return List.copyOf(lookups);
    }

    @Override
    public Optional<Identity> getIdentity(String rlzyId) {
        return Optional.of(new Identity(rlzyId, "员工", "D1", "部门", List.of("EMPLOYEE"), null));
    }

    @Override
    public Set<String> listSubordinateRlzyIds(String rlzyId) {
        return Set.of();
    }

    @Override
    public synchronized JsonNode read(ReadRequest request) {
        reads.add(request);
        var result = JsonNodeFactory.instance.objectNode();
        if (request.operation() == ReadOperation.PAYSLIP) {
            return result.put("amount", 51234);
        }
        return result.put("days", 10).put("elapsedMs", reads.size());
    }

    @Override
    public synchronized WriteReceipt write(WriteRequest request) {
        writes.add(request);
        if (mode == Mode.TIMEOUT_UNKNOWN) {
            throw new IllegalStateException("模拟写入超时，回执不可查");
        }
        var key = new ReceiptLookup(request.rlzyId(), request.operation(), request.effectId());
        var receipt = receipts.computeIfAbsent(key, ignored -> new WriteReceipt("receipt-" + writes.size(), "accepted"));
        if (mode == Mode.CRASH_AFTER_COMMIT) {
            throw new SimulatedCrash();
        }
        return receipt;
    }

    @Override
    public synchronized Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup) {
        lookups.add(lookup);
        return Optional.ofNullable(receipts.get(lookup));
    }
}
