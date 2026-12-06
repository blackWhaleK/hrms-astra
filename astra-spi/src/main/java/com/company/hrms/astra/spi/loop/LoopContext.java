package com.company.hrms.astra.spi.loop;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.OpState;

import java.util.Optional;

/** 会话绑定的运行时操作端口，写入账本和执行副作用仍由内核控制。 */
public interface LoopContext {

    /** 同一会话的驱动可共享调度监视器，外部输入仍通过账本独立提交。 */
    default Object schedulingMonitor() {
        return this;
    }

    String sessionKey();

    Actor actor();

    Optional<OpState> opState();

    boolean claimInput(InputBoundary boundary);

    ParkedResume resumeParked();

    StepOutcome checkpoint();

    StepOutcome respond();

    StepOutcome drainTools();

    StepOutcome compact();

    StepOutcome finishFailure();

    StepOutcome finishCancelled();

    /** 收件箱认领边界，避免在尚有未闭合工具调用时插入用户消息。 */
    enum InputBoundary {
        NEXT_STEP,
        NEXT_TURN
    }

    /** 尝试恢复挂起回合后的结果，只有已重开时才可继续执行锁定的回合。 */
    enum ParkedResume {
        NONE,
        WAITING,
        OPENED
    }
}
