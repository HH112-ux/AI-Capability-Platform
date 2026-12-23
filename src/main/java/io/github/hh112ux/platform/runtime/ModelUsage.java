package io.github.hh112ux.platform.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** A model receipt confirms tokens. A price calculation alone never proves a supplier bill. */
public final class ModelUsage {
    private ModelUsage() {}

    // Run snapshots hold JSON nodes, live evaluation receipts use Java scalars.
    private static String scalar(Object value) {
        return value instanceof JsonNode node ? node.asString("") : String.valueOf(value);
    }

    public static Map<String, Object> describe(Map<String, Object> receipt, JsonNode calls) {
        if (calls == null || calls.isEmpty()) return receipt;
        var usage = new LinkedHashMap<>(receipt);
        usage.put("calls", calls);
        boolean unknown = "UNKNOWN".equals(scalar(receipt.get("usageStatus"))) || !receipt.containsKey("providerAttempts");
        boolean estimated = Boolean.parseBoolean(scalar(receipt.get("estimated")));
        usage.put("usageStatus", unknown ? "UNKNOWN" : estimated ? "ESTIMATED" : "CONFIRMED");
        usage.put("costStatus", unknown || !Boolean.parseBoolean(scalar(receipt.get("pricingConfigured"))) ? "UNKNOWN" : "ESTIMATED");
        return usage;
    }
}
