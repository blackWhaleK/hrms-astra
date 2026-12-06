package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.spi.SpiChecks;

import java.util.List;

/** 请求侧的模型消息投影，工具响应只携带已按信任和敏感级别处理的摘要。 */
public sealed interface ModelMessage permits ModelMessage.User, ModelMessage.Assistant, ModelMessage.Tool {

    /** 运行时在安全边界从收件箱认领的用户正文。 */
    record User(String text) implements ModelMessage {
        public User {
            SpiChecks.text(text, "text");
        }
    }

    /** 助手正文及工具调用提议，按模型给出的顺序保留调用标识。 */
    record Assistant(String text, List<ModelToolCall> toolCalls) implements ModelMessage {
        public Assistant {
            text = text == null ? "" : text;
            toolCalls = SpiChecks.list(toolCalls, "toolCalls");
            SpiChecks.names(toolCalls.stream().map(ModelToolCall::toolUseId).toList(), "toolCalls.toolUseId");
        }
    }

    /** 与一条调用提议配对的模型可见摘要。 */
    record Tool(String toolUseId, String toolName, String summaryText) implements ModelMessage {
        public Tool {
            SpiChecks.text(toolUseId, "toolUseId");
            SpiChecks.text(toolName, "toolName");
            SpiChecks.require(summaryText != null, "summaryText");
        }
    }
}
