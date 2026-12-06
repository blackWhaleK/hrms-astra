package com.company.hrms.astra.spi.tool;

/** 工具重放声明。已发出且结果未知的写操作仍须由运行时用原幂等键核验。 */
public enum ReplayPolicy {
    SAFE,
    IDEMPOTENT,
    NEVER
}
