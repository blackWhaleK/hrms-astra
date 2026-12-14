package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.SpiChecks;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 单个网关的只读接入参数。凭据不参与诊断输出，模型与流式开关由回合快照提供。 */
public record XzGatewayOptions(
        String baseUrl, @DefaultValue("/xzgateway/api/v1/chat") String chatPath,
        boolean sslSkipVerify, @DefaultValue("55000") int timeoutMs, String accessCode,
        @DefaultValue("0.7") double temperature, @DefaultValue("2048") int maxCompletionTokens,
        @DefaultValue("true") boolean includeStreamUsage, @DefaultValue("openai_tool") ToolMessageMode toolMessageMode,
        Headers headers) {

    public XzGatewayOptions {
        SpiChecks.text(baseUrl, "base-url");
        SpiChecks.require(chatPath != null && chatPath.startsWith("/"), "chat-path");
        SpiChecks.require(timeoutMs > 0 && maxCompletionTokens > 0, "timeout-ms/max-completion-tokens");
        SpiChecks.require(temperature > 0 && temperature <= 1, "temperature");
        // 在交给 JDK 前拒绝非法凭据，避免其异常回显整个认证头。
        SpiChecks.require(accessCode != null && accessCode.matches("[!-~]+"), "网关凭据");
        SpiChecks.require(headers != null && toolMessageMode != null, "headers/tool-message-mode");
    }

    @Override
    public String toString() {
        return "XzGatewayOptions[已脱敏]";
    }

    /** 代理的多轮工具消息协议。 */
    public enum ToolMessageMode { OPENAI_TOOL, USER_ENVELOPE }

    /** 不包含人员身份、调用流水和认证信息的公共头模板。 */
    public record Headers(String reqSysId, String sourSysId, @DefaultValue("1001") String servId,
                          String subServId, String bizScenario, String branchId,
                          @DefaultValue("1") String userIdType, String info, boolean enableThinking) {
        public Headers {
            SpiChecks.text(reqSysId, "req-sys-id");
            SpiChecks.text(sourSysId, "sour-sys-id");
            SpiChecks.text(servId, "serv-id");
            SpiChecks.text(subServId, "sub-serv-id");
            SpiChecks.text(bizScenario, "biz-scenario");
            SpiChecks.text(userIdType, "user-id-type");
        }
    }
}
