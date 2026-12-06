package com.company.hrms.astra.store.pg.typehandler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/** 线程安全的 BIGINT[] 处理器，每次绑定和读取均释放 JDBC 数组。 */
public final class BigintListTypeHandler extends BaseTypeHandler<List<Long>> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, List<Long> value, JdbcType jdbcType)
            throws SQLException {
        Array array = statement.getConnection().createArrayOf("bigint", value.toArray(Long[]::new));
        try {
            statement.setArray(index, array);
        } finally {
            array.free();
        }
    }

    @Override
    public List<Long> getNullableResult(ResultSet result, String column) throws SQLException {
        return decode(result.getArray(column));
    }

    @Override
    public List<Long> getNullableResult(ResultSet result, int index) throws SQLException {
        return decode(result.getArray(index));
    }

    @Override
    public List<Long> getNullableResult(CallableStatement statement, int index) throws SQLException {
        return decode(statement.getArray(index));
    }

    private static List<Long> decode(Array array) throws SQLException {
        if (array == null) {
            // 兼容历史账本中用数据库 NULL 表示空引用列表的写法。
            return List.of();
        }
        try {
            return Arrays.asList((Long[]) array.getArray());
        } finally {
            array.free();
        }
    }
}
