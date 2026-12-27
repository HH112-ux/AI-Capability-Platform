package io.github.hh112ux.platform.evaluation;

import java.util.Map;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;
import io.github.hh112ux.platform.kernel.UsageReceipt;
import io.github.hh112ux.platform.runtime.ModelUsage;
import io.github.hh112ux.platform.runtime.RunRepository;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

final class EvaluationUsage {
    private final ObjectMapper mapper;
    private final String currency;
    private final ArrayNode calls;
    private Map<String, Object> receipt = Map.of();

    EvaluationUsage(ObjectMapper mapper, String currency) {
        this.mapper = mapper;
        this.currency = currency;
        this.calls = mapper.createArrayNode();
    }

    void dispatch(Dispatch dispatch) {
        calls.add(mapper.valueToTree(dispatch));
    }

    void receive(UsageReceipt value) {
        receipt = RunRepository.Usage.from(value, currency).asMap();
    }

    Map<String, Object> snapshot() {
        return calls.isEmpty() ? Map.of("usageStatus", "NOT_APPLICABLE", "costStatus", "NOT_APPLICABLE")
                : ModelUsage.describe(receipt, calls);
    }
}
