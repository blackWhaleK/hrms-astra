package com.company.hrms.astra.core;

import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

record ApprovalPresentation(String summary, ObjectNode preview) {
    private static final String DAYS = "days";
    private static final int MAX_LEAVE_DAYS = 366;
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Map<WriteOperation, List<String>> DATE_FIELDS = Map.of(
            WriteOperation.LEAVE_APPLY, List.of("start_date", "end_date"),
            WriteOperation.ATTENDANCE_CORRECTION_APPLY, List.of("work_date"),
            WriteOperation.ONBOARDING_CREATE, List.of("start_date"),
            WriteOperation.TRANSFER_APPLY, List.of("effective_date"));

    static ApprovalPresentation from(ToolExecution invocation) {
        String description = invocation.tool().definition().schema().description();
        var preview = CoreJson.object();
        WriteOperation operation = invocation.tool().operation();
        if (operation == null) {
            return new ApprovalPresentation(description, preview);
        }

        // 审批台只接收显式列出的业务日期和天数，原始请求仍由锁定回合的工具调用恢复。
        JsonNode args = invocation.arguments();
        var dates = new ArrayList<String>();
        for (String field : DATE_FIELDS.getOrDefault(operation, List.of())) {
            String value = args.path(field).textValue();
            if (value != null && DATE.matcher(value).matches()) {
                preview.put(field, value);
                dates.add(value);
            }
        }
        if (operation == WriteOperation.LEAVE_APPLY) {
            var days = args.path(DAYS);
            if (days.isIntegralNumber() && days.canConvertToInt() && days.intValue() > 0
                    && days.intValue() <= MAX_LEAVE_DAYS) {
                preview.put(DAYS, days.intValue());
            }
        }
        String summary = dates.isEmpty() ? description : description + "（" + String.join(" 至 ", dates) + "）";
        return new ApprovalPresentation(summary, preview);
    }
}
