package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.store.pg.mapper.RegisterMapper;
import com.company.hrms.astra.store.pg.mapper.RegisterMapper.RegisterRow;

import java.util.Map;
import java.util.stream.Collectors;

final class PgRegisterRows {
    private final RegisterMapper mapper;

    PgRegisterRows(RegisterMapper mapper) {
        this.mapper = mapper;
    }

    Map<RegisterCell.Key, RegisterCell> load(String sessionKey) {
        return PgValues.executeMapper(() -> mapper.load(sessionKey)).stream()
                .collect(Collectors.toUnmodifiableMap(RegisterRow::key, RegisterRow::cell));
    }

    void sync(LedgerState previous, LedgerState next) {
        String sessionKey = next.sessionKey();
        for (var key : previous.registers().keySet()) {
            if (!next.registers().containsKey(key)) {
                mapper.delete(sessionKey, key);
            }
        }
        next.registers().forEach((key, cell) -> {
            if (!cell.equals(previous.registers().get(key))) {
                PgValues.executeMapper(() -> mapper.upsert(sessionKey, key, cell));
            }
        });
    }
}
