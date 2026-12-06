package com.company.hrms.astra.spi.loop;

/** 一次驱动调用后的调度状态，挂起与结束均允许交还工作线程。 */
public enum StepOutcome {
    IDLE,
    RUNNING,
    PARKED,
    TURN_ENDED
}
