package com.company.hrms.astra.store.db.mapper;

import org.apache.ibatis.session.ResultContext;
import org.apache.ibatis.session.ResultHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** 每次查询独立使用。在 Java 复核快照后分页，避免先物化全部候选及其敏感字段。 */
final class DecisionPage<T> implements ResultHandler<T> {
    private final Predicate<T> visible;
    private final int limit;
    private final int offset;
    private final List<T> rows = new ArrayList<>();
    private int matched;

    DecisionPage(Predicate<T> visible, int limit, int offset) {
        this.visible = visible;
        this.limit = limit;
        this.offset = offset;
    }

    static <T> DecisionPage<T> counter(Predicate<T> visible) {
        return new DecisionPage<>(visible, 0, 0);
    }

    @Override
    public void handleResult(ResultContext<? extends T> context) {
        T row = context.getResultObject();
        if (!visible.test(row)) {
            return;
        }
        matched++;
        if (limit == 0 || matched <= offset) {
            return;
        }
        rows.add(row);
        if (rows.size() == limit) {
            context.stop();
        }
    }

    int matched() {
        return matched;
    }

    List<T> rows() {
        return List.copyOf(rows);
    }
}
