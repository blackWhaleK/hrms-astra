package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolResult;

import java.util.List;

import static com.company.hrms.astra.hr.plugin.HrReadTools.*;

/** L4 工资条插件。仅运行时的加密明细通道接收薪资金额。 */
public final class HrPayrollPlugin implements AstraPlugin {
    private final List<ToolDef> tools;

    public HrPayrollPlugin(HrmsGateway gateway) {
        tools = List.of(define(schema("hr_payslip", "查询本人月度工资条并在安全卡片查看", PAY_MONTH),
                Sensitivity.L4, EVERY_ROLE, invocation -> {
                    var details = fetch(gateway, ReadOperation.PAYSLIP, invocation);
                    return details.isNull() || details.isMissingNode()
                            ? ToolResult.confidentialEmpty() : ToolResult.confidential(details);
                }));
    }

    @Override public String pluginId() { return "hrms.payroll"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "薪酬安全卡"; }
    @Override public String description() { return "仅本人可查看的月度工资条"; }
    @Override public List<ToolDef> tools() { return tools; }
}
