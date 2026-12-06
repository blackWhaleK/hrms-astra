package com.company.hrms.astra.protocol;

/** 规格书定义的账本事件名，供生产者与投影器共用。 */
public final class EventTypes {

    public static final String SESSION_START = "session/start";
    public static final String TURN_START = "turn/start";
    public static final String TURN_END = "turn/end";
    public static final String STEP_START = "step/start";
    public static final String STEP_END = "step/end";
    public static final String USER_MESSAGE = "user/message";
    public static final String REQUEST_HEADER = "request/header";
    public static final String REQUEST_SENT = "request/sent";
    public static final String ASSISTANT_MESSAGE = "assistant/message";
    public static final String TOOL_CALL = "tool/call";
    public static final String TOOL_RESULT = "tool/result";
    public static final String EFFECT_INTENT = "effect/intent";
    public static final String EFFECT_SETTLED = "effect/settled";
    public static final String DECISION_STATE = "decision/state";
    public static final String BUDGET_STATE = "budget.state";
    public static final String COST_LEDGER = "cost/ledger";
    public static final String COMPACTION_SUMMARY = "compaction/summary";
    public static final String INBOX = "inbox";
    public static final String OP_MARK = "x/core/op-mark";
    public static final String TURN_REVISION_PIN = "x/core/turn-revision-pin";
    public static final String UNCERTAIN_EFFECT_FENCE = "x/core/uncertain-effect-fence";
    public static final String TOOL_ARGUMENT_RECOVERY = "x/core/tool-argument-recovery";

    private EventTypes() {
    }
}
