package com.company.hrms.astra.store.db.typehandler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;

/** 线程安全的纯日期处理器，避免 A 模式将日期转换成带时分秒的时间戳。 */
public final class IsoDateTypeHandler extends BaseTypeHandler<LocalDate> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, LocalDate value, JdbcType jdbcType)
            throws SQLException {
        statement.setString(index, value.toString());
    }

    @Override
    public LocalDate getNullableResult(ResultSet result, String column) throws SQLException {
        return toLocalDate(result.getString(column));
    }

    @Override
    public LocalDate getNullableResult(ResultSet result, int index) throws SQLException {
        return toLocalDate(result.getString(index));
    }

    @Override
    public LocalDate getNullableResult(CallableStatement statement, int index) throws SQLException {
        return toLocalDate(statement.getString(index));
    }

    private static LocalDate toLocalDate(String value) {
        return value == null ? null : LocalDate.parse(value);
    }
}
