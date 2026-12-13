package com.company.hrms.astra.store.db;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.store.db.mapper.RegisterMapper;
import com.company.hrms.astra.store.db.mapper.RegisterMapper.RegisterRow;

import java.util.Map;
import java.util.stream.Collectors;

final class DbRegisterRows {
    private final RegisterMapper mapper;

    DbRegisterRows(RegisterMapper mapper) {
        this.mapper = mapper;
    }

    Map<RegisterCell.Key, RegisterCell> load(String sessionKey) {
        return DbValues.executeMapper(() -> mapper.load(sessionKey)).stream()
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
                // 会话行已锁定，按预演快照替换变化的寄存器。标量和原文必须来自同一版本。
                if (previous.registers().containsKey(key)) {
                    mapper.delete(sessionKey, key);
                }
                var value = cell.value();
                mapper.insert(sessionKey, key, cell, value.path("pending").asBoolean(), value.path("kind").textValue());
            }
        });
    }
}
