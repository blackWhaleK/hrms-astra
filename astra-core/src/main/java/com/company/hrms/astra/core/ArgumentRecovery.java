package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.spi.tool.ToolDef;

final class ArgumentRecovery {
    private static final String REGISTER = EventTypes.TOOL_ARGUMENT_RECOVERY;

    private ArgumentRecovery() {
    }

    static boolean disabled(LedgerState state, ToolDef tool) {
        var cell = state.registers().get(new RegisterCell.Key(REGISTER, key(state, tool)));
        return !tool.meta().readOnly() && cell != null && cell.value().path("disabled").asBoolean();
    }

    static void observe(SessionJournal.Batch batch, ToolDef tool, boolean valid) {
        if (tool.meta().readOnly() || disabled(batch.state(), tool)) {
            return;
        }
        String key = key(batch.state(), tool);
        var cell = batch.state().registers().get(new RegisterCell.Key(REGISTER, key));
        int previous = cell == null ? 0 : cell.value().path("count").asInt();
        if (previous == 0 && valid) {
            return;
        }
        int count = valid ? 0 : previous + 1;
        batch.register(REGISTER, new SessionJournal.Register(REGISTER, key), CoreJson.object().put("count", count)
                .put("toolName", tool.name()).put("disabled", count >= tool.meta().invalidArgumentLimit()));
    }

    private static String key(LedgerState state, ToolDef tool) {
        return state.openTurn().number() + ":" + tool.name();
    }
}
