package com.company.hrms.astra.store.db.typehandler;

import com.company.hrms.astra.spi.tool.ToolMeta;

/** 线程安全地从 TEXT 读取已发布的工具安全策略。 */
public final class ToolMetaTypeHandler extends JsonTextTypeHandler<ToolMeta> {
    public ToolMetaTypeHandler() {
        super(ToolMeta.class);
    }
}
