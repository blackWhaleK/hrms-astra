package com.company.hrms.astra.store.db.typehandler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.sql.Timestamp;

/** 线程安全的 TIMESTAMPTZ 处理器，以 UTC 保留账本时间点及数据库微秒精度。 */
public final class InstantTimestamptzTypeHandler extends BaseTypeHandler<Instant> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, Instant value, JdbcType jdbcType)
            throws SQLException {
        statement.setTimestamp(index, Timestamp.from(value));
    }

    @Override
    public Instant getNullableResult(ResultSet result, String column) throws SQLException {
        return toInstant(result.getTimestamp(column));
    }

    @Override
    public Instant getNullableResult(ResultSet result, int index) throws SQLException {
        return toInstant(result.getTimestamp(index));
    }

    @Override
    public Instant getNullableResult(CallableStatement statement, int index) throws SQLException {
        return toInstant(statement.getTimestamp(index));
    }

    private static Instant toInstant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
