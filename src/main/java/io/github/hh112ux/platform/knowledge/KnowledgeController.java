package io.github.hh112ux.platform.knowledge;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class KnowledgeController {

    private final KnowledgeService service;
    private final CallerResolver callerResolver;

    public KnowledgeController(KnowledgeService service, CallerResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @PostMapping("/admin/knowledge/spaces")
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeSpaceView createSpace(@PathVariable String applicationId,
                                          @Valid @RequestBody KnowledgeSpaceRequest request,
                                          Authentication authentication) {
        return service.createSpace(caller(applicationId, authentication), request);
    }

    @GetMapping("/knowledge/spaces")
    public List<KnowledgeSpaceView> spaces(@PathVariable String applicationId,
                                          Authentication authentication) {
        return service.spaces(caller(applicationId, authentication));
    }

    @PostMapping("/admin/knowledge/{spaceKey}/documents")
    public KnowledgeDocumentView upsertDocument(@PathVariable String applicationId,
                                                @PathVariable String spaceKey,
                                                @Valid @RequestBody KnowledgeDocumentRequest request,
                                                @RequestParam(defaultValue = "false") boolean restricted,
                                                Authentication authentication) {
        return service.upsertDocument(caller(applicationId, authentication), spaceKey, request, restricted);
    }

    @GetMapping("/knowledge/{spaceKey}/documents")
    public List<KnowledgeDocumentView> documents(@PathVariable String applicationId,
                                                 @PathVariable String spaceKey,
                                                 Authentication authentication) {
        return service.documents(caller(applicationId, authentication), spaceKey);
    }

    @DeleteMapping("/admin/knowledge/{spaceKey}/documents/{sourceKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDocument(@PathVariable String applicationId,
                               @PathVariable String spaceKey,
                               @PathVariable String sourceKey,
                               Authentication authentication) {
        service.deleteDocument(caller(applicationId, authentication), spaceKey, sourceKey);
    }

    @PostMapping("/admin/knowledge/{spaceKey}/indexes/{targetRevision}/activate")
    public KnowledgeSpaceView activateIndex(@PathVariable String applicationId,
                                             @PathVariable String spaceKey,
                                             @PathVariable long targetRevision,
                                             @Valid @RequestBody KnowledgeIndexActivationRequest request,
                                             Authentication authentication) {
        return service.activateIndex(caller(applicationId, authentication), spaceKey, targetRevision, request);
    }

    @PostMapping("/knowledge/{spaceKey}/search")
    public List<KnowledgeSearchResult> search(@PathVariable String applicationId,
                                              @PathVariable String spaceKey,
                                              @Valid @RequestBody KnowledgeSearchRequest request,
                                              Authentication authentication) {
        return service.search(caller(applicationId, authentication), spaceKey, request);
    }

    @PutMapping("/admin/knowledge/{spaceKey}/documents/{id}/acl")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void replaceAcl(@PathVariable String applicationId, @PathVariable String spaceKey,
                           @PathVariable UUID id, @Valid @RequestBody KnowledgeAcl acl,
                           Authentication authentication) {
        service.replaceAcl(caller(applicationId, authentication), spaceKey, id, acl);
    }

    private Caller caller(String applicationId, Authentication authentication) {
        return callerResolver.require(applicationId, authentication);
    }
}
