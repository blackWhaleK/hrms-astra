package com.company.hrms.astra.store.db.typehandler;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

abstract class JsonTextTypeHandler<T> extends BaseTypeHandler<T> {
    private static final JsonMapper JSON = new JsonMapper();

    private final JavaType valueType;

    JsonTextTypeHandler(Class<T> valueType) {
        this.valueType = JSON.constructType(valueType);
    }

    JsonTextTypeHandler(TypeReference<T> type) {
        this.valueType = JSON.getTypeFactory().constructType(type);
    }

    T nullValue() {
        return null;
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, T value, JdbcType jdbcType)
            throws SQLException {
        try {
            statement.setString(index, JSON.writeValueAsString(value));
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "持久化 JSON 无法序列化", Map.of(), cause);
        }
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
            return nullValue();
        }
        try {
            return JSON.readValue(json, valueType);
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "账本 JSON 无法读取", Map.of(), cause);
        }
    }
}
