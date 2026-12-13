package com.company.hrms.astra.store.db.typehandler;

import com.fasterxml.jackson.core.type.TypeReference;

import java.util.List;

/** 以标准 JSON 文本保存列表，历史空列还原为空列表。处理器无可变状态。 */
public final class TextListTypeHandler extends JsonTextTypeHandler<List<String>> {
    public TextListTypeHandler() {
        super(new TypeReference<>() {});
    }

    @Override
    List<String> nullValue() {
        return List.of();
    }
}
