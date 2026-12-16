package com.company.hrms.astra.store.db;

import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.store.db.mapper.AdminReportMapper;
import com.company.hrms.astra.store.db.mapper.AdminReportMapper.Usage;
import com.company.hrms.astra.store.db.mapper.SessionMapper.SessionRow;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneId;

/** 在账本事务中按上海业务日累加已预演的事件，审批续跑沿用原回合。 */
final class DailyUsage {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String UNKNOWN = "(unknown)";
    private static final int MODEL_LIMIT = 128;
    private final AdminReportMapper mapper;
    private final TransactionTemplate savepoint;

    DailyUsage(AdminReportMapper mapper, PlatformTransactionManager manager) {
        this.mapper = mapper;
        savepoint = new TransactionTemplate(manager);
        savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    void add(SessionRow session, Event event) {
        // 本地确定性桥接不消耗模型资源，连 turn/start 也不能计入日报。
        if (DbMcpCatalog.MCP_ID.equals(session.loopId())) {
            return;
        }
        boolean turn = EventTypes.TURN_START.equals(event.type());
        if (!turn && !EventTypes.COST_LEDGER.equals(event.type())) {
            return;
        }
        var data = event.data();
        if (turn && "approval-resume".equals(data.path("trigger").asText())) {
            return;
        }
        // 与 cost/ledger 使用同一锁定模型。仅旧回合没有快照时才回查 Agent 修订。
        String model = data.path("model").textValue();
        if (turn && (model == null || model.isBlank())) {
            model = mapper.primaryModel(session.agentId(), data.path("agentRevision").asInt());
        }
        var delta = new Usage(event.at().atZone(SHANGHAI).toLocalDate(), key(session.deptId()), session.agentId(),
                key(model), turn ? 1 : 0, turn ? 0 : Math.max(0, data.path("inputTokens").asLong()),
                turn ? 0 : Math.max(0, data.path("outputTokens").asLong()));
        if (mapper.increment(delta) == 1) {
            return;
        }
        // 不同会话可能同时创建同一日汇总。仅回滚冲突的插入，保留外层账本事务。
        try {
            savepoint.executeWithoutResult(status -> mapper.insert(delta));
        } catch (DuplicateKeyException concurrentInsert) {
            if (mapper.increment(delta) != 1) {
                throw concurrentInsert;
            }
        }
    }

    private static String key(String value) {
        if (value == null || value.isBlank()) {
            return UNKNOWN;
        }
        return value.substring(0, Math.min(value.length(), MODEL_LIMIT));
    }
}
