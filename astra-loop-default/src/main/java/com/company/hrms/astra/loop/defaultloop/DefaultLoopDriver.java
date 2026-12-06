package com.company.hrms.astra.loop.defaultloop;

import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.spi.loop.LoopContext;
import com.company.hrms.astra.spi.loop.LoopDriver;
import com.company.hrms.astra.spi.loop.StepOutcome;

import java.util.Objects;

/** 从账本程序计数器调度下一阶段，驱动实例自身不保留需要恢复的状态。 */
public final class DefaultLoopDriver implements LoopDriver {
    private final LoopContext context;

    public DefaultLoopDriver(LoopContext context) {
        this.context = Objects.requireNonNull(context);
    }

    @Override
    public StepOutcome advance() {
        synchronized (context.schedulingMonitor()) {
            return advance(context.opState().orElse(null));
        }
    }

    private StepOutcome advance(OpState op) {
        if (op == null) {
            return switch (context.resumeParked()) {
                case OPENED -> StepOutcome.RUNNING;
                case WAITING -> StepOutcome.PARKED;
                case NONE -> context.claimInput(LoopContext.InputBoundary.NEXT_TURN)
                        ? StepOutcome.RUNNING : StepOutcome.IDLE;
            };
        }
        if (op.control().status() == OpState.ControlStatus.CANCEL_REQUESTED) {
            return context.finishCancelled();
        }
        return switch (op.phase().kind()) {
            case CHECKPOINT -> {
                context.claimInput(LoopContext.InputBoundary.NEXT_STEP);
                yield context.checkpoint();
            }
            case MODEL -> context.respond();
            case TOOLS -> context.drainTools();
            case COMPACTION -> context.compact();
            case FAILURE -> context.finishFailure();
        };
    }
}
