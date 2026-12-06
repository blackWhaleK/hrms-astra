package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

/** 工具输出快照，界面明细独立交给运行时加密后写入账本。 */
public record ToolResult(
        String summaryText,
        Trust trust,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) JsonNode uiDetails
) {
    public static final String CONFIDENTIAL_SUMMARY = "已查询到受保护的明细，请在界面查看。";

    public static final String CONFIDENTIAL_EMPTY_SUMMARY = "未查询到对应的受保护明细记录。";

    public ToolResult {
        SpiChecks.require(summaryText != null, "summaryText");
        SpiChecks.require(trust != null, "trust");
        if (uiDetails != null) {
            uiDetails = SpiChecks.json(uiDetails, "uiDetails");
        }
    }

    public static ToolResult confidential(JsonNode uiDetails) {
        SpiChecks.require(uiDetails != null && !uiDetails.isNull(), "uiDetails");
        return new ToolResult(CONFIDENTIAL_SUMMARY, Trust.TRUSTED, uiDetails);
    }

    public static ToolResult confidentialEmpty() {
        return new ToolResult(CONFIDENTIAL_EMPTY_SUMMARY, Trust.TRUSTED, null);
    }

    @Override
    public JsonNode uiDetails() {
        return uiDetails == null ? null : uiDetails.deepCopy();
    }

    boolean isConfidential() {
        if (trust != Trust.TRUSTED) {
            return false;
        }
        if (uiDetails == null) {
            return CONFIDENTIAL_EMPTY_SUMMARY.equals(summaryText);
        }
        return !uiDetails.isNull() && CONFIDENTIAL_SUMMARY.equals(summaryText);
    }

    @Override
    public String toString() {
        return "ToolResult[trust=" + trust + "]";
    }
}
