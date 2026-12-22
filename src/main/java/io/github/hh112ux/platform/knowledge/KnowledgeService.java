package io.github.hh112ux.platform.knowledge;

import java.util.List;
import java.util.UUID;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;
import io.github.hh112ux.platform.knowledge.retrieval.HybridRetrievalService;

import io.github.hh112ux.platform.access.Caller;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeService {

    private final KnowledgeRepository repository;

    private final HybridRetrievalService retrieval;

    public void replaceAcl(Caller caller, String spaceKey, UUID id, KnowledgeAcl acl) {
        repository.replaceAcl(caller, spaceKey, id, acl);
    }

    public KnowledgeService(KnowledgeRepository repository, HybridRetrievalService retrieval) {
        this.retrieval = retrieval;
        this.repository = repository;
    }

    public KnowledgeSpaceView createSpace(Caller caller, KnowledgeSpaceRequest request) {
        caller.require("knowledge.manage");
        return repository.createSpace(caller, request);
    }

    public List<KnowledgeSpaceView> spaces(Caller caller) {
        caller.require("knowledge.read");
        return repository.spaces(caller);
    }

    public KnowledgeDocumentView upsertDocument(Caller caller, String spaceKey, KnowledgeDocumentRequest request) {
        caller.require("knowledge.manage");
        return repository.upsertDocument(caller, spaceKey, request);
    }

    @Transactional
    public KnowledgeDocumentView upsertDocument(Caller caller, String spaceKey, KnowledgeDocumentRequest request,
                                                boolean restricted) {
        var document = upsertDocument(caller, spaceKey, request);
        if (restricted) {
            replaceAcl(caller, spaceKey, document.documentId(), new KnowledgeAcl(false, Set.of(caller.subject())));
        }
        return document;
    }

    public List<KnowledgeDocumentView> documents(Caller caller, String spaceKey) {
        caller.require("knowledge.read");
        return repository.documents(caller, spaceKey);
    }

    public void deleteDocument(Caller caller, String spaceKey, String sourceKey) {
        caller.require("knowledge.manage");
        repository.deleteDocument(caller, spaceKey, sourceKey);
    }

    public KnowledgeSpaceView activateIndex(Caller caller, String spaceKey, long targetRevision,
                                            KnowledgeIndexActivationRequest request) {
        caller.require("knowledge.manage");
        return repository.activateIndex(caller, spaceKey, targetRevision, request.expectedCurrentRevision());
    }

    public void requireVisible(Caller caller, String spaceKey, long revision, List<UUID> chunks) {
        retrieval.requireVisible(caller, spaceKey, revision, chunks);
    }

    public List<KnowledgeSearchResult> search(Caller caller, String spaceKey, KnowledgeSearchRequest request) {
        caller.require("knowledge.read");
        return retrieval.search(caller, spaceKey, request);
    }
}
