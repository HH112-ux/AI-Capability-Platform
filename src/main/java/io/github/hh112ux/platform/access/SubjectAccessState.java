package io.github.hh112ux.platform.access;

import java.time.Instant;

public record SubjectAccessState(String tenantId, String applicationId, String subject,
                                 boolean blocked, String reason, String source,
                                 String changedBy, Instant changedAt) {
}
