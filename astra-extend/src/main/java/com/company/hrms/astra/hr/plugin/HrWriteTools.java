package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteRequest;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

import static com.company.hrms.astra.hr.plugin.HrReadTools.*;
import static com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation.*;

final class HrWriteTools {
    private static final String LEAVE_TYPE = "leave_type";
    private static final String CLOCK_SIDE = "clock_side";
    private static final String CORRECTED_TIME = "corrected_time";
    private static final String PHONE = "phone";
    private static final String CANDIDATE_NAME = "candidate_name";
    private static final String JOB_TITLE = "job_title";
    private static final String EFFECTIVE_DATE = "effective_date";
    private static final String REASON = "reason";
    private static final int DESCRIPTION_LIMIT = 512;
    private static final String DATE_PATTERN = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$";

    private HrWriteTools() {
    }

    static ToolDef leave(HrmsGateway gateway) {
        var schema = schema("提交请假申请", LEAVE_TYPE, START_DATE, END_DATE);
        var properties = properties(schema);
        date(properties, START_DATE);
        date(properties, END_DATE);
        staffTarget(properties);
        reason(properties);
        return define(gateway, LEAVE_APPLY, schema, EVERY_ROLE);
    }

    static ToolDef correction(HrmsGateway gateway) {
        var schema = schema("提交补卡申请", WORK_DATE, CLOCK_SIDE, CORRECTED_TIME);
        var properties = properties(schema);
        date(properties, WORK_DATE);
        field(properties, CLOCK_SIDE).putArray("enum").add("IN").add("OUT");
        field(properties, CORRECTED_TIME).put("pattern", "^(?:[01][0-9]|2[0-3]):[0-5][0-9]$");
        staffTarget(properties);
        reason(properties);
        return define(gateway, ATTENDANCE_CORRECTION_APPLY, schema, EVERY_ROLE);
    }

    static ToolDef contact(HrmsGateway gateway) {
        var schema = schema("提交联系电话变更申请", PHONE);
        var properties = properties(schema);
        field(properties, PHONE).put("pattern", "^\\+?[0-9][0-9 -]{5,24}$");
        staffTarget(properties);
        return define(gateway, CONTACT_UPDATE, schema, EVERY_ROLE);
    }

    static ToolDef onboarding(HrmsGateway gateway) {
        var schema = schema("提交入职申请", CANDIDATE_NAME, WriteOperation.TARGET_DEPT_ID, JOB_TITLE,
                START_DATE);
        var properties = properties(schema);
        date(properties, START_DATE);
        return define(gateway, ONBOARDING_CREATE, schema, HR);
    }

    static ToolDef transfer(HrmsGateway gateway) {
        var schema = schema("提交员工调岗申请", TARGET, WriteOperation.TARGET_DEPT_ID, JOB_TITLE,
                EFFECTIVE_DATE);
        var properties = properties(schema);
        date(properties, EFFECTIVE_DATE);
        reason(properties);
        return define(gateway, TRANSFER_APPLY, schema, HR);
    }

    private static ToolDef define(HrmsGateway gateway, WriteOperation operation, ObjectNode schema, Set<String> roles) {
        var meta = new ToolMeta(false, false, true, ReplayPolicy.IDEMPOTENT, Sensitivity.L3, roles, Set.of(),
                DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        String description = schema.remove("description").asText();
        return new ToolDef(new ToolSchema(operation.toolName(), description, schema), meta, invocation -> {
            SpiChecks.text(invocation.effectId(), "effectId");
            // 入职申请尚无内部员工行，需要授权的是目标部门。
            String target = operation == ONBOARDING_CREATE ? null : HrReadTools.target(invocation);
            var receipt = gateway.write(new WriteRequest(invocation.actor().rlzyId(), operation, target,
                    invocation.effectId(), invocation.arguments()));
            var result = JsonNodeFactory.instance.objectNode().put("receipt_id", receipt.receiptId())
                    .put("status", receipt.status());
            return new ToolResult(result.toString(), Trust.UNTRUSTED, null);
        });
    }

    private static ObjectNode schema(String description, String... required) {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false)
                .put("description", description);
        var properties = schema.putObject("properties");
        var fields = schema.putArray("required");
        for (String name : required) {
            field(properties, name);
            fields.add(name);
        }
        return schema;
    }

    private static ObjectNode properties(ObjectNode schema) {
        return (ObjectNode) schema.path("properties");
    }

    private static ObjectNode field(ObjectNode properties, String name) {
        return properties.putObject(name).put("type", "string").put("minLength", 1).put("maxLength", 64);
    }

    private static void date(ObjectNode properties, String name) {
        field(properties, name).put("pattern", DATE_PATTERN);
    }

    private static void staffTarget(ObjectNode properties) {
        field(properties, TARGET);
    }

    private static void reason(ObjectNode properties) {
        field(properties, REASON).put("maxLength", DESCRIPTION_LIMIT);
    }
}
