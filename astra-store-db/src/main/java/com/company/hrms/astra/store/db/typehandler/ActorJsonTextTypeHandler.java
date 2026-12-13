package com.company.hrms.astra.store.db.typehandler;

import com.company.hrms.astra.protocol.Actor;

/** 线程安全的 JSON 处理器，按协议序列化并校验事件中的身份快照。 */
public final class ActorJsonTextTypeHandler extends JsonTextTypeHandler<Actor> {
    public ActorJsonTextTypeHandler() {
        super(Actor.class);
    }
}
