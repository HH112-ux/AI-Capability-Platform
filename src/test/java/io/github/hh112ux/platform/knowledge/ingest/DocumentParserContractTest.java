package io.github.hh112ux.platform.knowledge.ingest;

import org.junit.jupiter.api.Test;

import io.github.hh112ux.platform.spi.AdapterContracts;

class DocumentParserContractTest {
    @Test
    void localReferenceParserSatisfiesContract() {
        AdapterContracts.documentParser(new KnowledgeFileParser());
    }
}
