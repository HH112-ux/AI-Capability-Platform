-- Reproduce V10's duplicate chunks for a revision present in two snapshots.
-- The active index sorts after the old index, independent of random UUIDs.
DO $fixture$
DECLARE
    tenant constant text := 'local-development-tenant';
    app text;
    space uuid;
    doc uuid;
    rev uuid;
    old_idx uuid;
    active_idx uuid;
BEGIN
    FOREACH app IN ARRAY ARRAY['product-a', 'product-b'] LOOP
        PERFORM set_config('app.tenant_id', tenant, true);
        PERFORM set_config('app.application_id', app, true);
        INSERT INTO knowledge_spaces (tenant_id, application_id, space_key, created_by)
            VALUES (tenant, app, 'legacy', 'fixture') RETURNING space_id INTO space;
        old_idx := ('10000000-0000-0000-0000-00000000000' || right(app,1))::uuid;
        active_idx := ('20000000-0000-0000-0000-00000000000' || right(app,1))::uuid;
        INSERT INTO knowledge_index_revisions
            (index_revision_id, tenant_id, application_id, space_id, revision, status, created_by)
            VALUES (old_idx, tenant, app, space, 1, 'SUPERSEDED', 'fixture'),
                   (active_idx, tenant, app, space, 2, 'ACTIVE', 'fixture');
        UPDATE knowledge_spaces SET active_index_revision_id = active_idx WHERE space_id = space;
        INSERT INTO knowledge_documents
            (tenant_id, application_id, space_id, source_key, title, current_revision, created_by)
            VALUES (tenant, app, space, 'policy', app, 1, 'fixture') RETURNING document_id INTO doc;
        INSERT INTO knowledge_document_revisions
            (tenant_id, application_id, document_id, revision, content_text, content_hash, created_by)
            VALUES (tenant, app, doc, 1, 'refund', encode(sha256('refund'::bytea),'hex'), 'fixture')
            RETURNING document_revision_id INTO rev;
        INSERT INTO knowledge_chunks
            (tenant_id, application_id, index_revision_id, document_id, document_revision_id,
             ordinal, content_text, start_offset, end_offset)
            VALUES (tenant, app, old_idx, doc, rev, 1, 'refund', 0, 6),
                   (tenant, app, active_idx, doc, rev, 1, 'refund', 0, 6);
    END LOOP;
END
$fixture$;
