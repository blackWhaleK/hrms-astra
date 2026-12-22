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
        int invalidArgumentLimit,
        EffectKind effectKind
) {
    public static final int DEFAULT_INVALID_ARGUMENT_LIMIT = 2;
    public static final int DEFAULT_OUTPUT_MAX_BYTES = 32 * 1024;
    public static final int AUTO_DEFER_THRESHOLD = 15;

    /** 决定工具是否需持久化意图、外部审批或本人交互。 */
    public enum EffectKind { NONE, LOCAL, INTERACTIVE, OUTWARD }

    public ToolMeta(boolean readOnly, boolean destructive, boolean outward, ReplayPolicy replay,
                    Sensitivity sensitivity, Set<String> requiredRoles, Set<String> verifiesTools,
                    DeferLoading deferLoading, int invalidArgumentLimit) {
        this(readOnly, destructive, outward, replay, sensitivity, requiredRoles, verifiesTools,
                deferLoading, invalidArgumentLimit, null);
    }

    public ToolMeta {
        // 旧快照不含分级，所有历史写操作仍须走外部审批与查单。
        if (effectKind == null) {
            effectKind = readOnly ? EffectKind.NONE : EffectKind.OUTWARD;
        }
        SpiChecks.require(replay != null, "replay");
        SpiChecks.require(sensitivity != null, "sensitivity");
        SpiChecks.require(deferLoading != null, "deferLoading");
        SpiChecks.require(invalidArgumentLimit > 0, "invalidArgumentLimit");
        requiredRoles = SpiChecks.names(requiredRoles, "requiredRoles");
        verifiesTools = SpiChecks.names(verifiesTools, "verifiesTools");
        verifiesTools.forEach(name -> ToolSchema.requireName(name, "verifiesTools"));

        SpiChecks.require(readOnly == (effectKind == EffectKind.NONE || effectKind == EffectKind.INTERACTIVE), "readOnly");
        SpiChecks.require(outward == (effectKind == EffectKind.OUTWARD), "outward");
        SpiChecks.require(!readOnly || !destructive, "destructive");
        SpiChecks.require(outward || verifiesTools.isEmpty(), "verifiesTools");
        SpiChecks.require(switch (effectKind) {
            case NONE, INTERACTIVE -> replay == ReplayPolicy.SAFE;
            case LOCAL -> replay == ReplayPolicy.IDEMPOTENT;
            case OUTWARD -> replay != ReplayPolicy.SAFE;
        }, "replay");
    }
}
