package io.github.hh112ux.platform.access;

public record IdpRevocationEventResponse(String eventId, boolean duplicate,
                                         boolean applied, boolean outOfOrder,
                                         SubjectAccessState state) {
}
