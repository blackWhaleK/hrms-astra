package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.spi.SpiChecks;

import java.util.Set;

/** 制度检索的不可变输入。角色取自可信身份快照，空分类集合表示不限分类。 */
public record PolicySearchRequest(Actor actor, String text, Set<String> categories) {
    public PolicySearchRequest {
        SpiChecks.require(actor != null, "actor");
        SpiChecks.text(text, "text");
        categories = SpiChecks.names(categories, "categories");
    }
}
