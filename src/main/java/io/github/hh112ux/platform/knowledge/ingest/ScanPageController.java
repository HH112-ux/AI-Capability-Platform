package io.github.hh112ux.platform.knowledge.ingest;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ScanPageController {
    private final CallerResolver callers;
    private final TenantScope scope;
    private final JdbcClient jdbc;

    ScanPageController(CallerResolver callers, TenantScope scope, JdbcClient jdbc) {
        this.callers = callers;
        this.scope = scope;
        this.jdbc = jdbc;
    }

    @Transactional
    @GetMapping("/api/v1/apps/{applicationId}/knowledge/{spaceKey}/documents/{documentId}/revisions/{revision}/pages")
    public ResponseEntity<List<Page>> pages(@PathVariable String applicationId, @PathVariable String spaceKey,
                                            @PathVariable UUID documentId, @PathVariable int revision,
                                            @RequestParam(required = false) Integer startOffset,
                                            @RequestParam(required = false) Integer endOffset,
                                            Authentication authentication) {
        var caller = callers.require(applicationId, authentication);
        caller.require("knowledge.read");
        scope.activate(caller);
        // As for the original download, lock the current document and check its live ACL.
        String text = jdbc.sql("""
                select r.content_text
                from knowledge_documents d join knowledge_spaces s on d.space_id = s.space_id
                join knowledge_document_revisions r on r.document_id = d.document_id and r.revision = d.current_revision
                join knowledge_document_object_links l on l.document_id = d.document_id and l.revision = r.revision
                join platform_objects o on o.object_id = l.object_id
                where d.tenant_id = :tenant and d.application_id = :app and s.space_key = :space
                  and d.document_id = :id and d.current_revision = :revision
                  and knowledge_can_read(d.document_id, :subject)
                  and o.status = 'COMMITTED' and lower(o.filename) like '%.pdf'
                  and d.source_uri = 'object:sha256:' || o.object_sha256
                  and right(r.content_text, 1) = chr(12)
                for share of d
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("space", spaceKey).param("id", documentId).param("revision", revision)
                .param("subject", caller.subject()).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_FILE_NOT_FOUND", "Scan pages are unavailable."));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locate(text, startOffset, endOffset));
    }

    static List<Page> locate(String text, Integer start, Integer end) {
        if ((start == null) != (end == null) || start != null && (start < 0 || start >= end || end > text.length())) {
            throw ApiException.badRequest("INVALID_INPUT", "Supply a valid citation range or omit both offsets.");
        }
        var pages = new ArrayList<Page>();
        int offset = 0;
        for (int number = 1; offset < text.length(); number++) {
            int limit = text.indexOf('\f', offset);
            if (limit < 0) throw ApiException.badRequest("INVALID_INPUT", "Missing page boundary.");
            int from = start == null ? offset : Math.max(offset, start);
            int to = end == null ? limit : Math.min(limit, end);
            if (start == null || from < to) {
                String page = text.substring(offset, limit);
                boolean sparse = page.codePoints().filter(Character::isLetterOrDigit).limit(8).count() < 8;
                pages.add(new Page(number, page, offset, limit, sparse,
                        start == null ? null : new Citation(from - offset, to - offset)));
            }
            offset = limit + 1;
        }
        return pages;
    }

    @Schema(name = "ScanPage")
    public record Page(int pageNumber, String text, int startOffset, int endOffset, boolean lowQuality,
                       Citation citation) {}
    @Schema(name = "ScanPageCitation")
    public record Citation(int pageStartOffset, int pageEndOffset) {}
}
