package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.ledger.StoredEvent;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 账本事件行的读写接口，持久化载荷只包含可见 JSON 和认证密文。 */
@Mapper
public interface EventMapper {
    List<EventRow> load(@Param("sessionKey") String sessionKey);

    int insert(StoredEvent row);

    /** 事件表的构造映射，恢复领域事件时保留故障行的序号。 */
    record EventRow(
            String sessionKey, long seq, String type, String lane, String origin, String trust,
            String register, String registerKey, List<Long> sourceEventSeqs, boolean ignorable,
            JsonNode data, byte[] detailsEnc, String uiDetailsDigest, Actor actor, Instant at,
            String integrityMode, String previousDigest, String digest
    ) {
        public EventRow {
            sourceEventSeqs = Collections.unmodifiableList(new ArrayList<>(sourceEventSeqs));
            data = data == null ? null : data.deepCopy();
            detailsEnc = detailsEnc == null ? null : detailsEnc.clone();
        }

        @Override
        public JsonNode data() {
            return data == null ? null : data.deepCopy();
        }

        @Override
        public byte[] detailsEnc() {
            return detailsEnc == null ? null : detailsEnc.clone();
        }

        public StoredEvent toStoredEvent() {
            try {
                var event = new Event(sessionKey, seq, type, lane, Origin.valueOf(origin), Trust.valueOf(trust),
                        register, registerKey, sourceEventSeqs, ignorable, data, null, actor, at);
                var integrity = new StoredEvent.Integrity(StoredEvent.Mode.valueOf(integrityMode), previousDigest,
                        digest, uiDetailsDigest);
                return new StoredEvent(event, detailsEnc, integrity);
            } catch (IllegalArgumentException | AstraException cause) {
                throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "GaussDB 账本事件行无法还原", Map.of("seq", seq), cause);
            }
        }
    }
}
