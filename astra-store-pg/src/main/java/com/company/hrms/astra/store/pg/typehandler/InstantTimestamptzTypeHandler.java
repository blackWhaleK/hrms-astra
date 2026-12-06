package com.company.hrms.astra.store.pg.typehandler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** 线程安全的 TIMESTAMPTZ 处理器，以 UTC 保留账本时间点及数据库微秒精度。 */
public final class InstantTimestamptzTypeHandler extends BaseTypeHandler<Instant> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, Instant value, JdbcType jdbcType)
            throws SQLException {
        statement.setObject(index, value.atOffset(ZoneOffset.UTC));
    }

    @Override
    public Instant getNullableResult(ResultSet result, String column) throws SQLException {
        return toInstant(result.getObject(column, OffsetDateTime.class));
    }

    @Override
    public Instant getNullableResult(ResultSet result, int index) throws SQLException {
        return toInstant(result.getObject(index, OffsetDateTime.class));
    }

    @Override
    public Instant getNullableResult(CallableStatement statement, int index) throws SQLException {
        return toInstant(statement.getObject(index, OffsetDateTime.class));
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
