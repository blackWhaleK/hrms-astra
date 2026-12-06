package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;

import java.util.HashSet;
import java.util.Set;

import static com.company.hrms.astra.protocol.EventTypes.TOOL_RESULT;

record Knowledge(Set<String> tools, Set<String> skills) {
    static Knowledge load(LedgerSnapshot snapshot) {
        var knownTools = new HashSet<String>();
        var knownSkills = new HashSet<String>();
        int turn = snapshot.state().lastTurn();
        for (var row : snapshot.events()) {
            if (!row.event().type().equals(TOOL_RESULT)) {
                continue;
            }
            var data = row.event().data();
            if (data.path("turn").asInt() == turn) {
                if (data.has("disclosedToolName")) {
                    knownTools.add(data.path("disclosedToolName").asText());
                }
                if (data.has("loadedSkillId")) {
                    knownSkills.add(data.path("loadedSkillId").asText());
                }
            }
        }
        return new Knowledge(Set.copyOf(knownTools), Set.copyOf(knownSkills));
    }
}
