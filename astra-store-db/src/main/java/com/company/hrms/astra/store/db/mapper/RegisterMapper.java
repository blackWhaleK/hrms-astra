package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.ledger.RegisterCell;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 寄存器投影接口，写入与对应的账本事件共享事务。 */
@Mapper
public interface RegisterMapper {
    List<RegisterRow> load(@Param("sessionKey") String sessionKey);

    int insert(@Param("sessionKey") String sessionKey, @Param("key") RegisterCell.Key key,
               @Param("cell") RegisterCell cell, @Param("pending") boolean pending, @Param("kind") String kind);

    int delete(@Param("sessionKey") String sessionKey, @Param("key") RegisterCell.Key key);

    /** 寄存器行的构造映射，可还原为账本用于校验的键与当前值。 */
    record RegisterRow(String register, String registerKey, long seq, JsonNode value, Instant updatedAt) {
        public RegisterRow {
            Objects.requireNonNull(register);
            Objects.requireNonNull(registerKey);
            Objects.requireNonNull(updatedAt);
            value = Objects.requireNonNull(value).deepCopy();
        }

        @Override
        public JsonNode value() {
            return value.deepCopy();
        }

        public RegisterCell.Key key() {
            return new RegisterCell.Key(register, registerKey);
        }

        public RegisterCell cell() {
            return new RegisterCell(seq, value, updatedAt);
        }
    }
}
