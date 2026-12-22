package io.github.hh112ux.platform.knowledge.ingest;

import java.net.URI;
import java.util.UUID;

import io.github.hh112ux.platform.access.CallerResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class KnowledgeUploadTaskController {
    private final CallerResolver callers;
    private final KnowledgeUploadTaskService tasks;

    public KnowledgeUploadTaskController(CallerResolver callers, KnowledgeUploadTaskService tasks) {
        this.callers = callers;
        this.tasks = tasks;
    }

    @PostMapping(path = "/admin/knowledge/{spaceKey}/upload-tasks", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(responses = @ApiResponse(responseCode = "202", description = "Upload task accepted",
            headers = @Header(name = "Location", description = "URL for querying upload task status",
                    schema = @Schema(type = "string", format = "uri")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = KnowledgeUploadTaskService.UploadTaskView.class))))
    public ResponseEntity<KnowledgeUploadTaskService.UploadTaskView> create(
            @PathVariable String applicationId, @PathVariable String spaceKey,
            @RequestParam @NotBlank @Size(max = 512) String sourceKey,
            @RequestParam(required = false) @Size(max = 1000) String title,
            @RequestParam(defaultValue = "false") boolean restricted,
            @RequestParam MultipartFile file,
            @RequestHeader("Idempotency-Key") @Size(max = 256) String idempotencyKey,
            Authentication authentication) {
        var view = tasks.create(callers.require(applicationId, authentication), spaceKey, sourceKey,
                title, restricted, file, idempotencyKey);
        return ResponseEntity.accepted().location(URI.create("/api/v1/apps/" + applicationId
                + "/knowledge/" + spaceKey + "/upload-tasks/" + view.taskId())).body(view);
    }

    @GetMapping("/knowledge/{spaceKey}/upload-tasks/{taskId}")
    public KnowledgeUploadTaskService.UploadTaskView get(@PathVariable String applicationId,
                                                          @PathVariable String spaceKey, @PathVariable UUID taskId,
                                                          Authentication authentication) {
        return tasks.get(callers.require(applicationId, authentication), spaceKey, taskId);
    }

    @PostMapping("/admin/knowledge/{spaceKey}/upload-tasks/{taskId}/cancel")
    public KnowledgeUploadTaskService.UploadTaskView cancel(@PathVariable String applicationId,
                                                             @PathVariable String spaceKey, @PathVariable UUID taskId,
                                                             Authentication authentication) {
        return tasks.cancel(callers.require(applicationId, authentication), spaceKey, taskId);
    }

    @PostMapping("/admin/knowledge/{spaceKey}/upload-tasks/{taskId}/retry")
    public KnowledgeUploadTaskService.UploadTaskView retry(@PathVariable String applicationId,
                                                            @PathVariable String spaceKey, @PathVariable UUID taskId,
                                                            Authentication authentication) {
        return tasks.retry(callers.require(applicationId, authentication), spaceKey, taskId);
    }
}
