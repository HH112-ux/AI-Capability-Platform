package io.github.hh112ux.platform.knowledge.ingest;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentView;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class KnowledgeFileController {
    private final CallerResolver callers;
    private final KnowledgeFileService files;

    public KnowledgeFileController(CallerResolver callers, KnowledgeFileService files) {
        this.callers = callers;
        this.files = files;
    }

    @PostMapping(path = "/admin/knowledge/{spaceKey}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public KnowledgeDocumentView upload(@PathVariable String applicationId, @PathVariable String spaceKey,
                                         @RequestParam @NotBlank @Size(max = 512) String sourceKey,
                                         @RequestParam(required = false) @Size(max = 1000) String title,
                                         @RequestParam(defaultValue = "false") boolean restricted,
                                         @RequestParam MultipartFile file, Authentication authentication) {
        return files.upload(callers.require(applicationId, authentication), spaceKey, sourceKey, title, file, restricted);
    }

    @GetMapping("/knowledge/{spaceKey}/documents/{documentId}/file")
    public ResponseEntity<byte[]> download(@PathVariable String applicationId, @PathVariable String spaceKey,
                                            @PathVariable UUID documentId, Authentication authentication) {
        var file = files.download(callers.require(applicationId, authentication), spaceKey, documentId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(file.mediaType()))
                .contentLength(file.bytes().length)
                .body(file.bytes());
    }
}
