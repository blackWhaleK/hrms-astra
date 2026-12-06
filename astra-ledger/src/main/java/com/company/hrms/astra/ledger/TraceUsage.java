package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.protocol.EventTypes.COST_LEDGER;
import static com.company.hrms.astra.protocol.EventTypes.REQUEST_HEADER;

final class TraceUsage {
    private TraceUsage() {
    }

    static Map<Long, Trace.Usage> index(List<StoredEvent> rows) {
        var seenRequests = new HashSet<Long>();
        var usages = new HashMap<Long, Trace.Usage>();
        for (var row : rows) {
            var event = row.event();
            if (row.hasEncryptedDetails()) {
                continue;
            }
            if (REQUEST_HEADER.equals(event.type())) {
                seenRequests.add(event.seq());
            } else if (COST_LEDGER.equals(event.type())) {
                var data = event.data();
                var reference = data.path("requestSeq");
                var input = data.path("inputTokens");
                var output = data.path("outputTokens");
                long requestSeq = reference.longValue();
                // 历史账本可能缺少单步来源，不能将相邻步骤的用量归给这次请求。
                if (nonNegativeLong(reference) && seenRequests.contains(requestSeq)
                        && event.sourceEventSeqs().equals(List.of(requestSeq))
                        && nonNegativeLong(input) && nonNegativeLong(output)) {
                    usages.putIfAbsent(requestSeq, new Trace.Usage(input.longValue(), output.longValue(), event.seq()));
                }
            }
        }
        return usages;
    }

    private static boolean nonNegativeLong(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
    }
}
