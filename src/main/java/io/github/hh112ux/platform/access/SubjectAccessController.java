package io.github.hh112ux.platform.access;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/admin/access/subjects/{subjectId}")
public class SubjectAccessController {

    private final SubjectAccessService service;
    private final CallerResolver callers;

    public SubjectAccessController(SubjectAccessService service, CallerResolver callers) {
        this.service = service;
        this.callers = callers;
    }

    @GetMapping
    public SubjectAccessState state(@PathVariable String applicationId, @PathVariable String subjectId,
                                    Authentication authentication) {
        return service.state(callers.require(applicationId, authentication), subjectId);
    }

    @PutMapping
    @ResponseStatus(HttpStatus.OK)
    public SubjectAccessState change(@PathVariable String applicationId, @PathVariable String subjectId,
                                     @Valid @RequestBody SubjectAccessRequest request,
                                     Authentication authentication) {
        return service.change(callers.require(applicationId, authentication), subjectId,
                request.blocked(), request.reason());
    }
}
