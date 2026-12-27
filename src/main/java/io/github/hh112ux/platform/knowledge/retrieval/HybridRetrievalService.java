package io.github.hh112ux.platform.knowledge.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class HybridRetrievalService {

    @Value("${platform.knowledge.k01-enabled:false}")
    private boolean k01Enabled;

    private static final int BATCH = 32;
    // Only these rows can enter either candidate list or leave the database for embedding.
    private static final String VISIBLE = """
            with visible as not materialized (
                select c.chunk_id, c.document_id, c.tenant_id, c.application_id, d.source_key, d.title,
                       dr.revision document_revision, i.revision index_revision, c.ordinal,
                       c.content_text, c.start_offset, c.end_offset, c.search_vector
                from knowledge_spaces s
                join knowledge_index_revisions i on i.index_revision_id = s.active_index_revision_id
                    and i.space_id = s.space_id and i.status = 'ACTIVE'
                join knowledge_index_documents m on m.index_revision_id = i.index_revision_id
                join knowledge_documents d on d.document_id = m.document_id and d.space_id = s.space_id
                join knowledge_document_revisions dr on dr.document_revision_id = m.document_revision_id
                    and dr.document_id = d.document_id and dr.revision = d.current_revision
                join knowledge_chunks c on c.document_revision_id = dr.document_revision_id and c.document_id = d.document_id
                where s.space_id = :space and c.index_revision_id = m.chunk_index_id and d.status = 'ACTIVE' and dr.status = 'ACTIVE'
                  and public.knowledge_can_read(d.document_id, :subject)
            )
            """;
    private static final String LEXICAL = """
            , q as (select to_tsquery('simple', nullif(:terms, '')) ts),
            lexical as (
                select v.*, greatest(coalesce(ts_rank_cd(v.search_vector, q.ts), 0),
                        case when position(lower(:query) in lower(v.content_text)) > 0 then 0.25 else 0 end)
                        + 0.05 * matches.n %s as score
                  from visible v cross join q
                  cross join lateral (
                     select count(*) n from unnest(string_to_array(:han, ' ')) t(term)
                      where position(t.term in v.content_text) > 0
                  ) matches
                  %s
                 where v.search_vector @@ q.ts or matches.n > 0 or position(lower(:query) in lower(v.content_text)) > 0 %s
                 order by score desc, v.document_id, v.ordinal limit :candidates
            )
            select false semantic, * from lexical
            """;
    // Include identifier matches before the candidate limit. Skip token splitting for ordinary queries.
    private static final String WITH_IDS = LEXICAL.formatted(
            "+ case when ids.matched then 1 else 0 end",
            "cross join lateral (select regexp_split_to_array(lower(v.content_text), '[^a-z0-9]+') "
                    + "@> cast(:identifiers as text[]) as matched) ids",
            "or ids.matched");
    private static final String WITHOUT_IDS = LEXICAL.formatted("", "", "");
    private static final String SEMANTIC = """
            union all
            select true semantic, * from (
                select v.*, %s as score
                  from visible v join knowledge_chunk_embeddings e on e.chunk_id = v.chunk_id
                 where e.model_id = :model
                 order by score asc limit :candidates
            ) nearest where nearest.score < 0.85
            """;
    private static final String PGVECTOR = """
            (e.embedding::public.vector(1536) operator(public.<=>) cast(cast(:embedding as real[]) as public.vector(1536)))
            """;
    // All vectors are unit normalized on ingestion, so cosine distance is 1 - dot product.
    private static final String EXACT = """
            (select 1.0 - sum(x * y) from unnest(e.embedding, cast(:embedding as real[])) as item(x,y))
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final TenantScope scope;
    private final EmbeddingClient client;
    private final EmbeddingProperties settings;
    private final CallerResolver callers;

    HybridRetrievalService(JdbcClient jdbc, TransactionTemplate transactions, TenantScope scope,
                           EmbeddingClient client, EmbeddingProperties settings, CallerResolver callers) {
        this.callers = callers;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scope = scope;
        this.client = client;
        this.settings = settings;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<KnowledgeSearchResult> search(Caller caller, String spaceKey, KnowledgeSearchRequest request) {
        return search(caller, spaceKey, request, true);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<KnowledgeSearchResult> lexical(Caller caller, String spaceKey, KnowledgeSearchRequest request) {
        return search(caller, spaceKey, request, false);
    }

    @Transactional
    public String requireCompleteIndex(Caller caller, String spaceKey) {
        caller.require("knowledge.manage");
        caller.require("knowledge.read");
        UUID id = space(caller, spaceKey);
        boolean complete = settings.mode() != EmbeddingProperties.Mode.DISABLED && jdbc.sql(VISIBLE + """
                select count(*) > 0 and count(e.chunk_id) = count(*)
                from visible v left join knowledge_chunk_embeddings e
                  on e.chunk_id = v.chunk_id and e.model_id = :model
                """).param("space", id).param("subject", caller.subject()).param("model", settings.modelId())
                .query(Boolean.class).single();
        if (!complete) {
            throw ApiException.conflict("KNOWLEDGE_EMBEDDINGS_INCOMPLETE",
                    "Comparison requires embeddings for all visible chunks in a non-empty index.");
        }
        return settings.modelId();
    }

    private List<KnowledgeSearchResult> search(Caller caller, String spaceKey, KnowledgeSearchRequest request,
                                               boolean includeVectors) {
        caller.require("knowledge.read");
        var plan = transactions.execute(status -> {
            scope.activate(caller);
            UUID space = space(caller, spaceKey);
            boolean ready = includeVectors && settings.mode() != EmbeddingProperties.Mode.DISABLED && jdbc.sql(VISIBLE + """
                    select exists(select 1 from visible v join knowledge_chunk_embeddings e on e.chunk_id = v.chunk_id
                                   where e.model_id = :model)
                    """)
                    .param("space", space).param("subject", caller.subject()).param("model", settings.modelId())
                    .query(Boolean.class).single();
            boolean vector = ready && jdbc.sql("""
                    select exists(select 1 from pg_extension where extname = 'vector' and extnamespace = 'public'::regnamespace)
                    """).query(Boolean.class).single();
            return new SearchPlan(space, ready, vector);
        });
        String query = request.query().strip();
        var terms = QueryTerms.terms(query, 32);
        if (plan.ready()) {
            callers.requireStillAllowed(caller);
        }
        float[] embedding = plan.ready() ? client.embed(List.of(query)).getFirst() : null;
        int topK = Math.clamp(request.topK(), 1, 50);
        var lexical = new ArrayList<KnowledgeSearchResult>();
        var semantic = new ArrayList<KnowledgeSearchResult>();
        // A single statement keeps the ACL and active revision identical for both branches.
        transactions.executeWithoutResult(status -> {
            scope.activate(caller);
            callers.requireStillAllowed(caller);
            var identifiers = k01Enabled ? QueryIdentifiers.in(query) : java.util.Set.<String>of();
            String sql = VISIBLE + (identifiers.isEmpty() ? WITHOUT_IDS : WITH_IDS);
            if (embedding != null) {
                sql += SEMANTIC.formatted(plan.vector() ? PGVECTOR : EXACT);
            }
            var statement = jdbc.sql("select * from (" + sql + ") ranked order by semantic, case when semantic then score else -score end, document_id, ordinal")
                    .param("space", plan.space()).param("subject", caller.subject()).param("query", query)
                    .param("terms", String.join(" | ", terms))
                    .param("han", terms.stream().filter(t -> Character.UnicodeScript.of(t.codePointAt(0))
                            == Character.UnicodeScript.HAN).collect(Collectors.joining(" ")))
                    .param("candidates", Math.max(topK * 3, 20));
            if (!identifiers.isEmpty()) {
                statement.param("identifiers", identifiers.toArray(String[]::new));
            }
            if (embedding != null) {
                statement.param("model", settings.modelId()).param("embedding", embedding);
            }
            statement.query(row -> {
                var branch = row.getBoolean("semantic") ? semantic : lexical;
                branch.add(new KnowledgeSearchResult(row.getObject("chunk_id", UUID.class),
                        row.getObject("document_id", UUID.class), row.getString("source_key"), row.getString("title"),
                        row.getInt("document_revision"), row.getLong("index_revision"), row.getString("content_text"),
                        row.getInt("start_offset"), row.getInt("end_offset"), row.getDouble("score")));
            });
        });
        return HybridReranker.rank(query, terms, topK, lexical, semantic, k01Enabled);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public IndexBatch index(Caller caller, String spaceKey) {
        caller.require("knowledge.manage");
        caller.require("knowledge.read");
        if (settings.mode() == EmbeddingProperties.Mode.DISABLED) {
            throw ApiException.unavailable("EMBEDDING_DISABLED", "Configure an embedding provider before indexing.");
        }
        UUID space = transactions.execute(status -> space(caller, spaceKey));
        List<Chunk> batch = transactions.execute(status -> {
            scope.activate(caller);
            return jdbc.sql(VISIBLE + """
                    select v.chunk_id, v.content_text from visible v
                     where not exists (select 1 from knowledge_chunk_embeddings e
                                       where e.chunk_id = v.chunk_id and e.model_id = :model)
                     order by v.document_id, v.ordinal limit :batch
                    """).param("space", space).param("subject", caller.subject()).param("model", settings.modelId())
                    .param("batch", BATCH + 1).query((row, index) ->
                            new Chunk(row.getObject("chunk_id", UUID.class), row.getString("content_text"))).list();
        });
        if (batch.isEmpty()) {
            return new IndexBatch(settings.modelId(), 0, 0, false);
        }

        List<String> texts = batch.stream().limit(BATCH).map(Chunk::text).toList();
        callers.requireStillAllowed(caller);
        var vectors = client.embed(texts);
        return transactions.execute(status -> {
            scope.activate(caller);
            callers.requireStillAllowed(caller);
            int inserted = 0;
            for (int i = 0; i < vectors.size(); i++) {
                inserted += jdbc.sql(VISIBLE + """
                        insert into knowledge_chunk_embeddings (tenant_id, application_id, chunk_id, model_id, embedding)
                        select tenant_id, application_id, chunk_id, :model, cast(:embedding as real[])
                          from visible where chunk_id = :chunk
                        on conflict (chunk_id, model_id) do nothing
                        """)
                        .param("space", space).param("subject", caller.subject()).param("model", settings.modelId())
                        .param("chunk", batch.get(i).id()).param("embedding", vectors.get(i)).update();
            }
            jdbc.sql("""
                    insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                    values (:tenant, :app, :subject, 'KNOWLEDGE_EMBEDDED', 'KNOWLEDGE_SPACE', :space,
                            jsonb_build_object('modelId', :model, 'processed', :count, 'inserted', :inserted))
                    """).param("tenant", caller.tenantId()).param("app", caller.applicationId()).param("subject", caller.subject())
                    .param("space", space.toString()).param("model", settings.modelId()).param("count", texts.size())
                    .param("inserted", inserted).update();
            return new IndexBatch(settings.modelId(), texts.size(), inserted, batch.size() > BATCH);
        });
    }

    /** Validate every excerpt in the pending prompt without another embedding call. */
    @Transactional(readOnly = true)
    public void requireVisible(Caller caller, String spaceKey, long revision, List<UUID> chunks) {
        caller.require("knowledge.read");
        UUID space = space(caller, spaceKey);
        int visible = jdbc.sql(VISIBLE + """
                select count(*) from visible where chunk_id in (:chunks) and index_revision = :revision
                """)
                .param("space", space).param("subject", caller.subject())
                .param("chunks", chunks).param("revision", revision).query(Integer.class).single();
        callers.requireStillAllowed(caller);
        if (visible != chunks.size()) {
            throw ApiException.conflict("KNOWLEDGE_EVIDENCE_CHANGED", "The selected evidence is no longer available.");
        }
    }

    private UUID space(Caller caller, String spaceKey) {
        scope.activate(caller);
        return jdbc.sql("""
                select space_id from knowledge_spaces
                 where tenant_id = :tenant and application_id = :app and space_key = :key
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId()).param("key", spaceKey)
                .query(UUID.class).optional().orElseThrow(() ->
                        ApiException.notFound("KNOWLEDGE_SPACE_NOT_FOUND", "The knowledge space is unavailable."));
    }

    public record IndexBatch(String modelId, int processed, int inserted, boolean hasMore) {}
    private record Chunk(UUID id, String text) {}
    private record SearchPlan(UUID space, boolean ready, boolean vector) {}
}
