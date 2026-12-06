package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 按会话原子追加的存储端口，事件、寄存器和链头在同一提交边界对读者生效。 */
public interface EventStore {

    LedgerSnapshot load(String sessionKey);

    /** 实现须在持有该会话写入权期间预演并校验预期链头序号。 */
    LedgerSnapshot append(AppendBatch batch);

    /** 同一物理存储的装饰器可共享进程内预演锁，实际提交仍由存储校验。 */
    default EventStore writingCoordinator() {
        return this;
    }

    default List<StoredEvent> readEvents(String sessionKey, long afterSeq, int limit) {
        LedgerFields.require(afterSeq >= 0 && limit > 0, "事件游标或分页数量无效");
        return load(sessionKey).events().stream().filter(row -> row.event().seq() > afterSeq).limit(limit).toList();
    }

    default Map<RegisterCell.Key, RegisterCell> readRegisters(String sessionKey) {
        return load(sessionKey).state().registers();
    }

    /** 以读取时的序号保护批量追加，失败后整批不会生效。 */
    record AppendBatch(String sessionKey, long expectedSeq, List<PendingEvent> events) {
        public AppendBatch {
            LedgerFields.require(sessionKey != null && !sessionKey.isBlank() && expectedSeq >= 0, "追加会话头无效");
            LedgerFields.require(events != null && !events.isEmpty() && events.stream().allMatch(Objects::nonNull),
                    "追加事件批次必须非空");
            events = List.copyOf(events);
        }
    }

    /** 追加输入携带事件与运行时已加密的明细，写入前移除事件对象中的明文。 */
    record PendingEvent(Event event, byte[] detailsEnc) {
        public PendingEvent {
            LedgerFields.require(event != null, "待追加事件缺失");
            detailsEnc = detailsEnc == null ? null : detailsEnc.clone();
        }

        @Override
        public byte[] detailsEnc() {
            return detailsEnc == null ? null : detailsEnc.clone();
        }
    }
}
