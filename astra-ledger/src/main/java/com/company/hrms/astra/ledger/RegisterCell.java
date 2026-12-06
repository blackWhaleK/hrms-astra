package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

/** 寄存器值快照与其账本位置，包含数据库投影重建所需的更新时间。 */
public record RegisterCell(long seq, JsonNode value, Instant updatedAt) {

    public RegisterCell {
        LedgerFields.require(seq > 0 && value != null && updatedAt != null, "寄存器快照不完整");
        value = value.deepCopy();
    }

    @Override
    public JsonNode value() {
        return value.deepCopy();
    }

    /** 会话内寄存器的双字段主键。 */
    public record Key(String register, String registerKey) {
        public Key {
            LedgerFields.require(register != null && !register.isBlank()
                    && registerKey != null && !registerKey.isBlank(), "寄存器主键无效");
        }
    }
}
