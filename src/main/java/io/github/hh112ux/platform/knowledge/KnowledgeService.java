package io.github.hh112ux.platform.knowledge;

import java.util.List;

import io.github.hh112ux.platform.access.Caller;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeService {

    private final KnowledgeRepository repository;

    public KnowledgeService(KnowledgeRepository repository) {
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

    public List<KnowledgeSearchResult> search(Caller caller, String spaceKey, KnowledgeSearchRequest request) {
        caller.require("knowledge.read");
        return repository.search(caller, spaceKey, request);
    }
}
