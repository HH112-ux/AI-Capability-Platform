package io.github.hh112ux.platform.access;

import java.time.Duration;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.idp-sync")
public record IdpSyncProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("IDP_WEBHOOK") String connectorName,
        @DefaultValue("") String activeKeyId,
        @DefaultValue("") String activeSecret,
        @DefaultValue("") String previousKeyId,
        @DefaultValue("") String previousSecret,
        @DefaultValue("PT5M") Duration maximumClockSkew,
        @DefaultValue("PT24H") Duration maximumEventAge,
        @DefaultValue("65536") int maximumBodyBytes) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    private static final int MINIMUM_SECRET_LENGTH = 32;

    public IdpSyncProperties {
        connectorName = connectorName == null ? "IDP_WEBHOOK" : connectorName.strip();
        activeKeyId = activeKeyId == null ? "" : activeKeyId.strip();
        activeSecret = activeSecret == null ? "" : activeSecret;
        previousKeyId = previousKeyId == null ? "" : previousKeyId.strip();
        previousSecret = previousSecret == null ? "" : previousSecret;
        maximumClockSkew = maximumClockSkew == null ? Duration.ofMinutes(5) : maximumClockSkew;
        maximumEventAge = maximumEventAge == null ? Duration.ofHours(24) : maximumEventAge;
        if (!NAME.matcher(connectorName).matches()) {
            throw new IllegalArgumentException("platform.idp-sync.connector-name is invalid.");
        }
        if (maximumClockSkew.compareTo(Duration.ofSeconds(1)) < 0
                || maximumClockSkew.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException(
                    "platform.idp-sync.maximum-clock-skew is outside the supported range.");
        }
        if (maximumEventAge.compareTo(Duration.ofMinutes(1)) < 0
                || maximumEventAge.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException(
                    "platform.idp-sync.maximum-event-age is outside the supported range.");
        }
        if (maximumBodyBytes < 256 || maximumBodyBytes > 1_048_576) {
            throw new IllegalArgumentException(
                    "platform.idp-sync.maximum-body-bytes is outside the supported range.");
        }
        if (enabled) {
            requireKey("active", activeKeyId, activeSecret);
            if (previousKeyId.isEmpty() != previousSecret.isEmpty()) {
                throw new IllegalArgumentException(
                        "platform.idp-sync.previous-key-id and previous-secret must be set together.");
            }
            if (!previousKeyId.isEmpty()) {
                requireKey("previous", previousKeyId, previousSecret);
                if (previousKeyId.equals(activeKeyId)) {
                    throw new IllegalArgumentException(
                            "platform.idp-sync.active-key-id and previous-key-id must differ.");
                }
            }
        }
    }

    private static void requireKey(String label, String keyId, String secret) {
        if (!NAME.matcher(keyId).matches() || secret.length() < MINIMUM_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "platform.idp-sync." + label + " key id or secret is invalid.");
        }
    }

    public String secretFor(String keyId) {
        if (!enabled || keyId == null) {
            return null;
        }
        if (keyId.equals(activeKeyId)) {
            return activeSecret;
        }
        if (!previousKeyId.isEmpty() && keyId.equals(previousKeyId)) {
            return previousSecret;
        }
        return null;
    }

    @Override
    public String toString() {
        return "IdpSyncProperties[enabled=" + enabled + ", connectorName=" + connectorName
                + ", activeKeyId=" + activeKeyId + ", previousKeyId=" + previousKeyId
                + ", maximumClockSkew=" + maximumClockSkew + ", maximumEventAge="
                + maximumEventAge + ", maximumBodyBytes=" + maximumBodyBytes + "]";
    }
}
