package io.github.hh112ux.platform.access;

import java.time.Instant;

public record IdpRevocationEvent(String eventId, String action, String tenantId,
                                 String applicationId, String subjectId, Instant occurredAt,
                                 Long sequence, String reason) {

    @Override
    public String toString() {
        return "IdpRevocationEvent[eventId=" + eventId + ", action=" + action
                + ", tenantId=" + tenantId + ", applicationId=" + applicationId
                + ", subjectId=" + subjectId + ", occurredAt=" + occurredAt
                + ", sequence=" + sequence + "]";
    }
}
