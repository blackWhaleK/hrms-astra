package com.company.hrms.astra.store.pg.typehandler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/** 线程安全的 TEXT[] 处理器，每次绑定和读取均释放 JDBC 数组。 */
public final class TextListTypeHandler extends BaseTypeHandler<List<String>> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, List<String> value, JdbcType jdbcType)
            throws SQLException {
        var array = statement.getConnection().createArrayOf("text", value.toArray(String[]::new));
        try {
            statement.setArray(index, array);
        } finally {
            array.free();
        }
    }

    @Override
    public List<String> getNullableResult(ResultSet result, String column) throws SQLException {
        return decode(result.getArray(column));
    }

    @Override
    public List<String> getNullableResult(ResultSet result, int index) throws SQLException {
        return decode(result.getArray(index));
    }

    @Override
    public List<String> getNullableResult(CallableStatement statement, int index) throws SQLException {
        return decode(statement.getArray(index));
    }

    private static List<String> decode(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        try {
            return List.of((String[]) array.getArray());
        } finally {
            array.free();
        }
    }
}
