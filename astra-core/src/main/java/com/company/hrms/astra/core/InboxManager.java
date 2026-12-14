package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.loop.LoopContext.InputBoundary;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Comparator;
import java.util.Map;
import java.util.Optional;

import static com.company.hrms.astra.protocol.EventTypes.INBOX;
import static com.company.hrms.astra.protocol.EventTypes.USER_MESSAGE;

/** 使用会话账本作为待认领队列和幂等记录，同一批次出队与写入用户消息。 */
public final class InboxManager {
    private final SessionJournal journal;

    InboxManager(SessionJournal journal) {
        this.journal = journal;
    }

    /** 客户端输入及其稳定去重键。 */
    public record Command(String clientId, String commandId, Kind kind, String text, String modelProvider) {
        public Command(String clientId, String commandId, Kind kind, String text) {
            this(clientId, commandId, kind, text, null);
        }

        public Command {
            SpiChecks.text(clientId, "clientId");
            SpiChecks.text(commandId, "commandId");
            SpiChecks.require(kind != null, "kind");
            SpiChecks.text(text, "text");
            modelProvider = SpiChecks.hasText(modelProvider) ? modelProvider.strip() : null;
        }
    }

    /** 消息的调度意图决定允许认领的边界。 */
    public enum Kind {
        PROMPT,
        STEER,
        FOLLOW_UP
    }

    public boolean enqueue(Command command) {
        var key = key(command);
        return journal.update(batch -> {
            if (batch.state().registers().containsKey(new RegisterCell.Key(INBOX, key))) {
                return false;
            }
            var data = CoreJson.object().put("clientId", command.clientId()).put("commandId", command.commandId())
                    .put("kind", command.kind().name()).put("text", command.text()).put("pending", true);
            if (command.modelProvider() != null) {
                data.put("modelProvider", command.modelProvider());
            }
            batch.register(INBOX, new SessionJournal.Register(INBOX, key), data);
            return true;
        });
    }

    static Optional<Command> claim(SessionJournal.Batch batch, InputBoundary boundary) {
        if (!safe(batch.state(), boundary)) {
            return Optional.empty();
        }
        return batch.state().registers().entrySet().stream()
                .filter(entry -> INBOX.equals(entry.getKey().register()) && eligible(entry.getValue().value(), boundary))
                .min(Comparator.comparingLong(entry -> entry.getValue().seq()))
                .map(entry -> claim(batch, entry));
    }

    private static Command claim(SessionJournal.Batch batch, Map.Entry<RegisterCell.Key, RegisterCell> entry) {
        var data = entry.getValue().value();
        var register = new SessionJournal.Register(INBOX, entry.getKey().registerKey());
        batch.register(INBOX, register, CoreJson.object().put("pending", false));
        var message = CoreJson.object().put("text", data.path("text").textValue())
                .put("kind", data.path("kind").textValue()).put("commandId", data.path("commandId").textValue());
        batch.add(new SessionJournal.Body(USER_MESSAGE, message, Origin.PRINCIPAL, Trust.TRUSTED), null, null, null);
        return new Command(data.path("clientId").textValue(), data.path("commandId").textValue(),
                Kind.valueOf(data.path("kind").asText()), data.path("text").textValue(), data.path("modelProvider").textValue());
    }

    private static boolean safe(LedgerState state, InputBoundary boundary) {
        var turn = state.openTurn();
        if (boundary == InputBoundary.NEXT_TURN) {
            return turn == null && state.parkedTurn() == null;
        }
        if (turn == null || turn.suspendedStep() != null) {
            return false;
        }
        var step = turn.openStep();
        // 空的打开步骤代表模型尚未返回，不能把 STEER 插入该步骤的请求与响应之间。
        return step == null || !step.calls().isEmpty()
                && step.calls().values().stream().allMatch(LedgerState.Call::completed);
    }

    private static boolean eligible(JsonNode data, InputBoundary boundary) {
        String kind = data.path("kind").asText();
        return data.path("pending").asBoolean() && (boundary == InputBoundary.NEXT_STEP
                ? Kind.STEER.name().equals(kind) : Kind.PROMPT.name().equals(kind) || Kind.FOLLOW_UP.name().equals(kind));
    }

    private static String key(Command command) {
        return Sha256.hex(JcsCanonicalizer.canonicalize(CoreJson.JSON.createArrayNode()
                .add(command.clientId()).add(command.commandId())));
    }
}
