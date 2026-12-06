package com.company.hrms.astra.server.identity;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.scope.DataScope;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 线程安全的可信身份与行级范围目录，缓存完整的授权快照。 */
@Component
public final class IdentityDirectory {
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final int CACHE_SIZE = 4096;

    private final HrmsGateway gateway;
    private final Set<String> administrators;
    private final Cache<String, Identity> identities = Caffeine.newBuilder().maximumSize(CACHE_SIZE)
            .expireAfterWrite(TTL).build();

    public IdentityDirectory(HrmsGateway gateway, @Value("${astra.identity.admin-rlzy-ids:}") String configuredAdmins) {
        this.gateway = gateway;
        administrators = Arrays.stream(configuredAdmins.split(",")).map(String::strip)
                .filter(id -> !id.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public Optional<Identity> find(String rlzyId) {
        return Optional.ofNullable(identities.get(rlzyId, id -> gateway.getIdentity(id)
                .filter(source -> source.rlzyId().equals(id)).map(this::resolve).orElse(null)));
    }

    private Identity resolve(HrmsGateway.Identity source) {
        var roles = new LinkedHashSet<>(source.roles());
        if (administrators.contains(source.rlzyId())) {
            roles.add("ADMIN");
        }
        var actor = new Actor(source.rlzyId(), source.name(), source.deptId(), source.deptName(), roles.stream().toList());
        return new Identity(actor, source.managerRlzyId(), scope(actor));
    }

    private DataScope scope(Actor actor) {
        if (actor.roles().contains("ADMIN")) {
            return new DataScope.All();
        }
        if (actor.roles().contains("HRBP")) {
            if (gateway instanceof MockHrmsGateway mock) {
                return mock.scopeFor(actor.rlzyId());
            }
            // HRBP 必须具备可信管辖表，不能以其员工部门冒充授权部门。
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "HRBP 数据范围不可用");
        }
        if (actor.roles().contains("MANAGER")) {
            return new DataScope.Subordinates(actor.rlzyId(), gateway.listSubordinateRlzyIds(actor.rlzyId()));
        }
        return new DataScope.Self(actor.rlzyId());
    }

    /** 绑定至请求或会话推进的身份与权限快照，可安全共享。 */
    public record Identity(Actor actor, String managerRlzyId, DataScope scope) {
    }
}
