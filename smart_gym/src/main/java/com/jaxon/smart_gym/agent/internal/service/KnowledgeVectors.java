package com.jaxon.smart_gym.agent.internal.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class KnowledgeVectors {

    private static final int BATCH_SIZE = 8;
    private static final int MAX_CANDIDATES = 300;

    private static final String SELECT_PENDING = """
            SELECT c.id, c.content, c.content_hash
            FROM knowledge_chunk c
            JOIN knowledge_document d ON d.id = c.document_id
            JOIN knowledge_source s ON s.id = d.source_id
            WHERE d.id = ?
              AND d.status IN ('DRAFT', 'PUBLISHED')
              AND s.source_type = 'PUBLIC_WEB'
              AND c.status = 'INDEXED'
              AND (c.embedding_json IS NULL OR c.embedding_model IS NULL
                   OR CAST(c.embedding_model AS BINARY) <> CAST(? AS BINARY))
            ORDER BY c.id
            LIMIT ?
            """;

    private static final String SAVE_VECTOR = """
            UPDATE knowledge_chunk c
            JOIN knowledge_document d ON d.id = c.document_id
            JOIN knowledge_source s ON s.id = d.source_id
            SET c.embedding_model = ?, c.embedding_json = ?
            WHERE c.id = ? AND c.content_hash = ? AND d.id = ?
              AND d.status IN ('DRAFT', 'PUBLISHED')
              AND s.source_type = 'PUBLIC_WEB'
              AND c.status = 'INDEXED'
              AND (c.embedding_json IS NULL OR c.embedding_model IS NULL
                   OR CAST(c.embedding_model AS BINARY) <> CAST(? AS BINARY))
            """;

    private static final String SELECT_VECTORS = """
            SELECT /*+ MAX_EXECUTION_TIME(500) */
                   c.id AS chunk_id, d.id AS document_id, d.title, d.version,
                   COALESCE(NULLIF(d.source_url, ''), s.source_url) AS source_url,
                   d.published_at, LEFT(c.content, 800) AS excerpt, c.embedding_json
            FROM knowledge_chunk c
            JOIN knowledge_document d ON d.id = c.document_id
            JOIN knowledge_source s ON s.id = d.source_id
            WHERE d.status = 'PUBLISHED' AND c.status = 'INDEXED'
              AND s.source_type = 'PUBLIC_WEB'
              AND COALESCE(NULLIF(d.source_url, ''), NULLIF(s.source_url, '')) IS NOT NULL
              AND CAST(c.embedding_model AS BINARY) = CAST(? AS BINARY)
              AND c.embedding_json IS NOT NULL
            ORDER BY c.id
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;
    private final Optional<EmbeddingModel> model;
    private final String modelKey;
    private final int dimensions;
    private final double minSimilarity;

    public KnowledgeVectors(
            JdbcTemplate jdbc,
            JsonMapper jsonMapper,
            Optional<EmbeddingModel> model,
            @Value("${smartgym.knowledge.embedding-key:}") String modelKey,
            @Value("${smartgym.knowledge.dimensions:1536}") int dimensions,
            @Value("${smartgym.knowledge.min-similarity:0.50}") double minSimilarity) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
        this.model = model;
        this.modelKey = modelKey.strip();

        if (this.modelKey.length() > 128 || dimensions < 1
                || !Double.isFinite(minSimilarity)
                || minSimilarity < -1 || minSimilarity > 1) {
            throw new IllegalArgumentException("Invalid knowledge embedding configuration");
        }
        this.dimensions = dimensions;
        this.minSimilarity = minSimilarity;
    }

    public boolean enabled() {
        return model.isPresent() && !modelKey.isBlank();
    }

    // 由管理端点直接调用，让远程模型请求在数据库事务之外执行。
    public BackfillResult backfill(long documentId) {
        if (!enabled()) {
            throw new IllegalStateException("Knowledge embeddings are disabled");
        }

        List<PendingChunk> chunks = jdbc.query(
                SELECT_PENDING,
                (rs, row) -> new PendingChunk(
                        rs.getLong("id"),
                        rs.getString("content"),
                        rs.getString("content_hash")),
                documentId, modelKey, BATCH_SIZE);

        if (chunks.isEmpty()) {
            return new BackfillResult(documentId, modelKey, 0, 0);
        }

        List<String> texts = chunks.stream().map(PendingChunk::content).toList();
        float[][] vectors = embed(texts);

        int written = 0;
        for (int i = 0; i < chunks.size(); i++) {
            PendingChunk chunk = chunks.get(i);
            written += jdbc.update(
                    SAVE_VECTOR, modelKey, jsonMapper.writeValueAsString(vectors[i]),
                    chunk.id(), chunk.hash(), documentId, modelKey);
        }
        return new BackfillResult(documentId, modelKey, chunks.size(), written);
    }

    List<KnowledgeRetriever.Candidate> search(String question, int limit) {
        if (!enabled()) {
            return List.of();
        }

        var rows = jdbc.query(
                SELECT_VECTORS,
                (rs, row) -> new VectorRow(
                        KnowledgeRetriever.readCandidate(rs, 0),
                        rs.getString("embedding_json")),
                modelKey, MAX_CANDIDATES + 1);

        if (rows.isEmpty()) {
            return List.of();
        }
        if (rows.size() > MAX_CANDIDATES) {
            throw new IllegalStateException("Knowledge vector scan limit exceeded");
        }

        float[] query = embed(List.of(question))[0];
        List<KnowledgeRetriever.Candidate> ranked = new ArrayList<>();

        for (VectorRow row : rows) {
            float[] vector;
            try {
                vector = jsonMapper.readValue(row.json(), float[].class);
            } catch (JacksonException malformed) {
                continue;
            }

            if (!valid(vector)) {
                continue;
            }

            double similarity = cosine(query, vector);
            if (similarity >= minSimilarity) {
                ranked.add(row.candidate().withRelevance(similarity));
            }
        }

        return ranked.stream()
                .sorted(Comparator.comparingDouble(KnowledgeRetriever.Candidate::relevance)
                        .reversed()
                        .thenComparingLong(KnowledgeRetriever.Candidate::chunkId))
                .limit(limit)
                .toList();
    }

    private float[][] embed(List<String> texts) {
        try {
            var results = model.orElseThrow().embedForResponse(texts).getResults();
            float[][] vectors = new float[texts.size()][];

            if (results.size() != vectors.length) {
                throw new IllegalStateException("Unexpected embedding count");
            }

            for (var result : results) {
                Integer index = result.getIndex();
                float[] output = result.getOutput();

                if (index == null || index < 0 || index >= vectors.length
                        || vectors[index] != null || !valid(output)) {
                    throw new IllegalStateException("Invalid embedding result");
                }

                vectors[index] = output;
            }
            return vectors;
        } catch (RuntimeException failure) {
            throw new EmbeddingFailure(failure);
        }
    }

    boolean valid(float[] vector) {
        if (vector == null || vector.length != dimensions) {
            return false;
        }

        double normSquared = 0;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                return false;
            }
            normSquared += (double) value * value;
        }
        return normSquared > 0;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;

        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }

        return Math.max(-1, Math.min(1, dot / Math.sqrt(normA * normB)));
    }

    private record PendingChunk(long id, String content, String hash) {
    }

    private record VectorRow(KnowledgeRetriever.Candidate candidate, String json) {
    }

    public record BackfillResult(
            long documentId, String embeddingModel, int selected, int written) {
    }

    public static class EmbeddingFailure extends RuntimeException {
        EmbeddingFailure(Throwable cause) {
            super("Knowledge embedding request failed", cause);
        }
    }

}
