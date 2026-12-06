package com.company.hrms.astra.loop.defaultloop;

import com.company.hrms.astra.spi.loop.LoopContext;
import com.company.hrms.astra.spi.loop.LoopDriver;
import com.company.hrms.astra.spi.loop.LoopFactory;

/** 默认五阶段循环的注册入口，可与其他 LoopFactory 版本并行存在。 */
public final class DefaultLoopFactory implements LoopFactory {
    @Override
    public String loopId() {
        return "astra.default";
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Override
    public LoopDriver create(LoopContext context) {
        return new DefaultLoopDriver(context);
    }
}
