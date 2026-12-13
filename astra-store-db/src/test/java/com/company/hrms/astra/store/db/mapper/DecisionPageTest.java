package com.company.hrms.astra.store.db.mapper;

import org.apache.ibatis.executor.result.DefaultResultContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DecisionPageTest {
    @Test
    void appliesTheOffsetOnlyToEligibleRowsAndStopsAtThePageBoundary() {
        var page = new DecisionPage<Integer>(n -> n % 2 == 0, 2, 1);
        var context = new DefaultResultContext<Integer>();
        for (int n = 1; n <= 8 && !context.isStopped(); n++) {
            context.nextResultObject(n);
            page.handleResult(context);
        }
        assertThat(page.rows()).containsExactly(4, 6);
        assertThat(context.getResultCount()).isEqualTo(6);
        assertThat(context.isStopped()).isTrue();
    }

    @Test
    void badgeCountsAllVisibleDecisionsWithoutRetainingSnapshots() {
        var counter = DecisionPage.<Integer>counter(n -> n > 1);
        var context = new DefaultResultContext<Integer>();
        for (int n = 1; n <= 4; n++) {
            context.nextResultObject(n);
            counter.handleResult(context);
        }
        assertThat(counter.matched()).isEqualTo(3);
        assertThat(counter.rows()).isEmpty();
        assertThat(context.isStopped()).isFalse();
    }
}
