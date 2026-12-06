package com.company.hrms.astra.store.pg.typehandler;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.postgresql.util.PGobject;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

abstract class JsonbTypeHandler<T> extends BaseTypeHandler<T> {
    private static final JsonMapper JSON = new JsonMapper();

    private final Class<T> valueType;

    JsonbTypeHandler(Class<T> valueType) {
        this.valueType = valueType;
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, T value, JdbcType jdbcType)
            throws SQLException {
        var jsonb = new PGobject();
        jsonb.setType("jsonb");
        try {
            jsonb.setValue(JSON.writeValueAsString(value));
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "持久化 JSON 无法序列化", Map.of(), cause);
        }
        statement.setObject(index, jsonb);
    }

    @Override
    public T getNullableResult(ResultSet result, String column) throws SQLException {
        return decode(result.getString(column));
    }

    @Override
    public T getNullableResult(ResultSet result, int index) throws SQLException {
        return decode(result.getString(index));
    }

    @Override
    public T getNullableResult(CallableStatement statement, int index) throws SQLException {
        return decode(statement.getString(index));
    }

    private T decode(String json) {
        if (json == null) {
            return null;
        }
        try {
            return JSON.readValue(json, valueType);
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "账本 JSON 无法读取", Map.of(), cause);
        }
    }
}
