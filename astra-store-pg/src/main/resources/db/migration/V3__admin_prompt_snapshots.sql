-- 首次升级先排空旧版写入者，再由 Flyway 串行执行 V3。
LOCK TABLE sessions, events IN SHARE MODE;

-- 旧修订仍可按精确绑定重建，新修订保存静态分段原文及各段摘要。
ALTER TABLE agent_revisions ADD COLUMN static_prompt_sections JSONB;

-- 同一个账本投影供历史回填和正常追加复用，避免升级前后统计口径漂移。
CREATE VIEW astra_usage_ledger_entries AS
SELECT e.session_key, e.seq, (e.at AT TIME ZONE 'Asia/Shanghai')::DATE AS stat_date,
       COALESCE(NULLIF(s.owner_dept_id, ''), '(unknown)') AS dept_id, s.agent_id,
       CASE WHEN e.type = 'turn/start' THEN COALESCE(r.primary_model, '(unknown)')
            ELSE COALESCE(LEFT(NULLIF(e.data ->> 'model', ''), 128), '(unknown)') END AS model,
       CASE WHEN e.type = 'turn/start' THEN 1 ELSE 0 END AS turn_count,
       CASE WHEN e.type = 'cost/ledger' AND (e.data ->> 'inputTokens') ~ '^[0-9]{1,19}$'
            THEN (e.data ->> 'inputTokens')::NUMERIC ELSE 0 END AS input_tokens,
       CASE WHEN e.type = 'cost/ledger' AND (e.data ->> 'outputTokens') ~ '^[0-9]{1,19}$'
            THEN (e.data ->> 'outputTokens')::NUMERIC ELSE 0 END AS output_tokens
FROM events e JOIN sessions s ON s.session_key = e.session_key
LEFT JOIN agent_revisions r ON e.type = 'turn/start' AND r.agent_id = s.agent_id
       AND r.revision_no = CASE WHEN (e.data ->> 'agentRevision') ~ '^[0-9]{1,10}$'
                               THEN (e.data ->> 'agentRevision')::BIGINT END
WHERE e.type = 'cost/ledger'
   OR (e.type = 'turn/start' AND (e.data ->> 'trigger') IS DISTINCT FROM 'approval-resume');

-- Flyway 串行执行迁移，回填与迁移记录同事务提交。首次升级需先排空旧版写入者。
INSERT INTO cost_daily (stat_date, dept_id, agent_id, model, turn_count, input_tokens, output_tokens)
SELECT stat_date, dept_id, agent_id, model, SUM(turn_count), SUM(input_tokens), SUM(output_tokens)
FROM astra_usage_ledger_entries
GROUP BY stat_date, dept_id, agent_id, model
ORDER BY stat_date, dept_id, agent_id, model
ON CONFLICT (stat_date, dept_id, agent_id, model) DO UPDATE
SET turn_count = EXCLUDED.turn_count, input_tokens = EXCLUDED.input_tokens, output_tokens = EXCLUDED.output_tokens;
