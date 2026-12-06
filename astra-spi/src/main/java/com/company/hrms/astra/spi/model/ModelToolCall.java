package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.spi.SpiChecks;

/** 模型提出的工具调用。保留原始参数文本，由运行时判定 JSON 和 Schema 错误。 */
public record ModelToolCall(String toolUseId, String name, String rawArguments) {

    public ModelToolCall {
        SpiChecks.text(toolUseId, "toolUseId");
        SpiChecks.text(name, "name");
        SpiChecks.require(rawArguments != null, "rawArguments");
    }
}
