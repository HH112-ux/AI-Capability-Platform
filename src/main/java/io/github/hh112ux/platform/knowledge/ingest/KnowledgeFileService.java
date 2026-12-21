package io.github.hh112ux.platform.knowledge.ingest;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentView;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class KnowledgeFileService {
    private final KnowledgeService knowledge;
    private final KnowledgeFileParser parser;
    private final KnowledgeFileScanner scanner;
    private final KnowledgeObjectStore objects;
    private final TransactionTemplate transactions;
    private final TenantScope scope;
    private final JdbcClient jdbc;

    KnowledgeFileService(KnowledgeService knowledge, KnowledgeFileParser parser,
                         KnowledgeObjectStore objects, TransactionTemplate transactions, TenantScope scope,
                         JdbcClient jdbc, KnowledgeFileScanner scanner) {
        this.scanner = scanner;
        this.knowledge = knowledge;
        this.parser = parser;
        this.objects = objects;
        this.transactions = transactions;
        this.scope = scope;
        this.jdbc = jdbc;
    }

    public KnowledgeDocumentView upload(Caller caller, String spaceKey, String sourceKey, String title,
                                         MultipartFile file, boolean restricted) {
        caller.require("knowledge.manage");
        if (file.getSize() > KnowledgeFileParser.MAX_FILE_BYTES) {
            throw KnowledgeFileParser.tooLarge();
        }
        byte[] bytes;
        try (var stream = file.getInputStream()) {
            bytes = stream.readNBytes(KnowledgeFileParser.MAX_FILE_BYTES + 1);
        } catch (IOException exception) {
            throw ApiException.badRequest("UPLOAD_FAILED", "The uploaded file could not be read.");
        }
        String name = file.getOriginalFilename();
        if (bytes.length > KnowledgeFileParser.MAX_FILE_BYTES) throw KnowledgeFileParser.tooLarge();
        scanner.check(bytes);
        var parsed = parser.parse(name, bytes);
        String digest = sha256(bytes);
        var request = new KnowledgeDocumentRequest(sourceKey, title == null || title.isBlank() ? name : title,
                "object:sha256:" + digest, parsed.text());
        // Parsing is outside the transaction. The original and searchable revision commit together.
        return transactions.execute(transaction -> {
            var document = knowledge.upsertDocument(caller, spaceKey, request, restricted);
            objects.put(caller, document.documentId(), document.revision(),
                    new KnowledgeObjectStore.File(name, parsed.mediaType(), digest, bytes));
            return document;
        });
    }

    public KnowledgeObjectStore.File download(Caller caller, String spaceKey, UUID documentId) {
        caller.require("knowledge.read");
        return transactions.execute(transaction -> {
            scope.activate(caller);
            var current = jdbc.sql("""
                    select d.current_revision, d.source_uri
                    from knowledge_documents d join knowledge_spaces s on d.space_id = s.space_id
                    where d.tenant_id = :tenant and d.application_id = :app and s.space_key = :space
                      and d.document_id = :id and knowledge_can_read(d.document_id, :subject)
                    for share of d
                    """)
                    .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                    .param("space", spaceKey).param("id", documentId).param("subject", caller.subject())
                    .query((row, index) -> new Current(row.getInt("current_revision"), row.getString("source_uri")))
                    .optional().orElseThrow(() -> ApiException.notFound("KNOWLEDGE_FILE_NOT_FOUND", "The file is unavailable."));
            var file = objects.get(caller, documentId, current.revision());
            if (!file.sha256().equals(sha256(file.bytes())) || !("object:sha256:" + file.sha256()).equals(current.sourceUri())) {
                throw ApiException.unavailable("KNOWLEDGE_FILE_INTEGRITY", "The original file could not be verified.");
            }
            return file;
        });
    }

    private record Current(int revision, String sourceUri) {}

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
