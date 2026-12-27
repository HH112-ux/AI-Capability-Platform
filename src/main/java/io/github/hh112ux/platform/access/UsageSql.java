package io.github.hh112ux.platform.access;

// Both reports require the same receipt evidence before an amount can be shown.
final class UsageSql {
    private UsageSql() {}

    static final String CLASSIFY_RECEIPTS = """
            ), classified as (
                select *,
                    case when (u->>'usageStatus') is distinct from 'UNKNOWN'
                           and u->>'providerAttempts' ~ '^[1-9][0-9]*$'
                           and nullif(u->>'model', '') is not null
                           and u->>'inputTokens' ~ '^[0-9]+$' and u->>'outputTokens' ~ '^[0-9]+$'
                         then u->>'estimated' end as estimated
                from receipts
            ), priced as (
                select *,
                    case when estimated in ('true','false') and u->>'pricingConfigured' = 'true'
                           and u->>'currency' = currency and u->>'costMicrounits' ~ '^[0-9]+$'
                         then (u->>'costMicrounits')::numeric end as price
                from classified
            )
            """;
}
