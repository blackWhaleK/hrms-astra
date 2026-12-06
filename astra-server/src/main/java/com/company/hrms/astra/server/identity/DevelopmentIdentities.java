package com.company.hrms.astra.server.identity;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** 共享开发身份自举和已鉴权切换器的开放条件，只投影模拟目录的最小身份信息。 */
@Component
public final class DevelopmentIdentities {
    static final String BOOTSTRAP_PATH = "/api/v1/me/dev-identities";
    private static final String MOCK_MODE = "mock";

    private final HrmsGateway gateway;
    private final MockHrmsDataMapper directory;
    private final boolean enabled;

    public DevelopmentIdentities(HrmsGateway gateway, MockHrmsDataMapper directory,
                                 @Value("${astra.identity.dev-switcher-enabled:false}") boolean switcher,
                                 @Value("${astra.hrms.mode:}") String mode) {
        this.gateway = gateway;
        this.directory = directory;
        enabled = switcher && MOCK_MODE.equals(mode) && gateway instanceof MockHrmsGateway;
    }

    public boolean enabled() {
        return enabled;
    }

    public List<Option> options() {
        if (!enabled) {
            return List.of();
        }
        return directory.findAllEmployeeIds().stream().map(gateway::getIdentity).flatMap(Optional::stream)
                .map(item -> new Option(item.rlzyId(), item.name())).toList();
    }

    /** 模拟身份简表，可供开发工作台选择初始身份。 */
    public record Option(@JsonProperty("rlzy_id") String rlzyId, String name) {
    }
}
