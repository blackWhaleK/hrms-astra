package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.spi.SpiChecks;

/** 单次推理结束后的完整响应，用量可在网关未报告时缺省。 */
public record ModelResponse(ModelMessage.Assistant message, FinishReason finishReason, Usage usage) {

    public ModelResponse {
        SpiChecks.require(message != null, "message");
        SpiChecks.require(finishReason != null, "finishReason");
    }

    /** 供运行时判断是否收尾、调度工具或修复截断。 */
    public enum FinishReason {
        STOP,
        TOOL_CALLS,
        LENGTH,
        OTHER
    }

    /** 网关报告的输入与输出 token 数。 */
    public record Usage(long inputTokens, long outputTokens) {
        public Usage {
            SpiChecks.require(inputTokens >= 0, "inputTokens");
            SpiChecks.require(outputTokens >= 0, "outputTokens");
        }
    }
}
