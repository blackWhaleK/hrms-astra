package com.company.hrms.astra.store.pg.typehandler;

import com.company.hrms.astra.protocol.Actor;

/** 线程安全的 JSONB 处理器，按协议序列化并校验事件中的身份快照。 */
public final class ActorJsonbTypeHandler extends JsonbTypeHandler<Actor> {
    public ActorJsonbTypeHandler() {
        super(Actor.class);
    }
}
