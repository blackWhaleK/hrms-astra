package com.company.hrms.astra.spi.scope;

import com.company.hrms.astra.protocol.AstraException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataScopeTest {

    private static final String SELF = "RL000001";
    private static final String SUBORDINATE = "RL000002";
    private static final String OUTSIDE = "RL000003";

    @Test
    void selfAndAllHaveDistinctRowScopes() {
        DataScope self = new DataScope.Self(SELF);
        DataScope all = new DataScope.All();

        assertThat(self.kind()).isEqualTo(DataScope.Kind.SELF);
        assertThat(self.allowsTarget(SELF)).isTrue();
        assertThat(self.allowsTarget(SUBORDINATE)).isFalse();
        assertThat(all.kind()).isEqualTo(DataScope.Kind.ALL);
        assertThat(all.allowsTarget(OUTSIDE)).isTrue();
    }

    @Test
    void subordinateScopeAllowsSelfAndOnlyTheTrustedSnapshot() {
        var members = new HashSet<>(Set.of(SUBORDINATE));
        DataScope scope = new DataScope.Subordinates(SELF, members);
        members.add(OUTSIDE);
        members.remove(SUBORDINATE);

        assertThat(scope.kind()).isEqualTo(DataScope.Kind.SUBORDINATES);
        assertThat(scope.allowsTarget(SELF)).isTrue();
        assertThat(scope.allowsTarget(SUBORDINATE)).isTrue();
        assertThat(scope.allowsTarget(OUTSIDE)).isFalse();
    }

    @Test
    void departmentScopeChecksResolvedMembershipAndFailsClosed() {
        var departments = new HashSet<>(Set.of("D01"));
        var membership = new HashMap<>(Map.of(SELF, "D02", SUBORDINATE, "D01"));
        DataScope scope = new DataScope.DeptSet(departments, membership);
        departments.add("D02");
        membership.put(OUTSIDE, "D01");

        assertThat(scope.kind()).isEqualTo(DataScope.Kind.DEPT_SET);
        assertThat(scope.allowsTarget(SUBORDINATE)).isTrue();
        assertThat(scope.allowsTarget(OUTSIDE)).isFalse();
        assertThat(scope.allowsTarget(SELF)).isFalse();
        assertThat(new DataScope.DeptSet(Set.of(), membership).allowsTarget(SUBORDINATE)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void everyScopeRejectsMissingTargetIds(String targetRlzyId) {
        List<DataScope> scopes = List.of(new DataScope.Self(SELF), new DataScope.Subordinates(SELF, Set.of()),
                new DataScope.DeptSet(Set.of(), Map.of()), new DataScope.All());

        assertThat(scopes).allSatisfy(scope -> assertThat(scope.allowsTarget(targetRlzyId)).isFalse());
    }

    @Test
    void rejectsInvalidScopeSnapshots() {
        assertThatThrownBy(() -> new DataScope.Self(null)).isInstanceOf(AstraException.class);
        assertThatThrownBy(() -> new DataScope.Subordinates(SELF, null)).isInstanceOf(AstraException.class);
        assertThatThrownBy(() -> new DataScope.DeptSet(Set.of(" "), Map.of())).isInstanceOf(AstraException.class);
        assertThatThrownBy(() -> new DataScope.DeptSet(Set.of("D01"), Map.of(SELF, "")))
                .isInstanceOf(AstraException.class);
    }
}
