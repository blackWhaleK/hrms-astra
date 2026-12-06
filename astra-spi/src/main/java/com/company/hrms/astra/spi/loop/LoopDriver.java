package com.company.hrms.astra.spi.loop;

/** 推进一步可恢复循环。驱动的恢复状态来自 LoopContext 所提供的账本投影。 */
@FunctionalInterface
public interface LoopDriver {

    StepOutcome advance();
}
