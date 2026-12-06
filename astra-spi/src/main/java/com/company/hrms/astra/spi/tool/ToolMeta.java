package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.spi.SpiChecks;

import java.util.Set;

/**
 * 工具风险、可见性与恢复策略的不可变声明，由运行时门卫消费。
 * verifiesTools 列出写工具在结果未知后可用于核验的只读工具。
 */
public record ToolMeta(
        boolean readOnly,
        boolean destructive,
        boolean outward,
        ReplayPolicy replay,
        Sensitivity sensitivity,
        Set<String> requiredRoles,
        Set<String> verifiesTools,
        DeferLoading deferLoading,
        int invalidArgumentLimit
) {
    public static final int DEFAULT_INVALID_ARGUMENT_LIMIT = 2;
    public static final int DEFAULT_OUTPUT_MAX_BYTES = 32 * 1024;
    public static final int AUTO_DEFER_THRESHOLD = 15;

    public ToolMeta {
        SpiChecks.require(replay != null, "replay");
        SpiChecks.require(sensitivity != null, "sensitivity");
        SpiChecks.require(deferLoading != null, "deferLoading");
        SpiChecks.require(invalidArgumentLimit > 0, "invalidArgumentLimit");
        requiredRoles = SpiChecks.names(requiredRoles, "requiredRoles");
        verifiesTools = SpiChecks.names(verifiesTools, "verifiesTools");
        verifiesTools.forEach(name -> ToolSchema.requireName(name, "verifiesTools"));

        // 写操作必须保留查单和未知结果围栏，不能声明为可直接安全重放。
        if (readOnly) {
            SpiChecks.require(!destructive, "destructive");
            SpiChecks.require(!outward, "outward");
            SpiChecks.require(verifiesTools.isEmpty(), "verifiesTools");
        } else {
            SpiChecks.require(replay != ReplayPolicy.SAFE, "replay");
        }
    }
}
