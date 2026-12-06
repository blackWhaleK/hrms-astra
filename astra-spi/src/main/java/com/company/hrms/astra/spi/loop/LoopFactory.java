package com.company.hrms.astra.spi.loop;

/** 按标识与版本注册 Loop 驱动，运行时注入绑定当前会话的恢复操作。 */
public interface LoopFactory {

    String loopId();

    String version();

    LoopDriver create(LoopContext context);
}
