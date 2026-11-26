package com.jaxon.smart_gym.admin.internal.service;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.net.URI;
import java.time.LocalDate;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.admin.internal.domain.AdminKnowledgeStatus;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeDetailResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeDocumentResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeSourceResponse;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.common.response.PageResponse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import com.jaxon.smart_gym.admin.internal.dto.request.CreateKnowledgeDocumentRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.CreateKnowledgeSourceRequest;

@Service
public class AdminKnowledgeService {

    private static final String FROM = """
            FROM knowledge_document d JOIN knowledge_source s ON s.id=d.source_id WHERE s.source_type='PUBLIC_WEB'
            """;
    private static final String FIELDS = """
            d.id, d.title, d.document_type, s.source_name,
            COALESCE(NULLIF(d.source_url, ''), s.source_url) AS url,
            d.version, d.status, d.published_at,
            (SELECT COUNT(*)
             FROM knowledge_chunk c
             WHERE c.document_id = d.id
               AND c.status = 'INDEXED'
            ) AS chunk_count,
            (SELECT COUNT(*)
             FROM knowledge_chunk c
             WHERE c.document_id = d.id
               AND c.status = 'INDEXED'
               AND c.embedding_json IS NOT NULL
               AND :embeddingModel <> ''
               AND CAST(c.embedding_model AS BINARY) = CAST(:embeddingModel AS BINARY)
            ) AS embedded_chunk_count
            """;

    private static final RowMapper<AdminKnowledgeDocumentResponse> DOCUMENT = (rs,
            rowNum) -> new AdminKnowledgeDocumentResponse(
                    rs.getLong("id"),
                    rs.getString("title"),
                    rs.getString("document_type"),
                    rs.getString("source_name"),
                    rs.getString("url"),
                    rs.getString("version"),
                    rs.getString("status"),
                    rs.getObject("published_at", LocalDate.class),
                    rs.getInt("chunk_count"),
                    rs.getInt("embedded_chunk_count"));

    private final AdminStore store;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final String embeddingModel;

    private final MarkdownChunker chunker = new MarkdownChunker();

    public AdminKnowledgeService(
            AdminStore store,
            JdbcTemplate jdbc,
            NamedParameterJdbcTemplate named,
            @Value("${smartgym.knowledge.embedding-key:}") String embeddingModel) {
        this.store = store;
        this.jdbc = jdbc;
        this.named = named;
        this.embeddingModel = embeddingModel.strip();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminKnowledgeDocumentResponse> list(
            String documentType, AdminKnowledgeStatus status, int page, int size) {
        var filters = new StringBuilder(FROM);
        var params = new MapSqlParameterSource("embeddingModel", embeddingModel);

        if (documentType != null && !documentType.isBlank()) {
            filters.append(" AND d.document_type=:type");
            params.addValue("type", documentType.strip());
        }

        if (status != null) {
            filters.append(" AND d.status=:status");
            params.addValue("status", status.name());
        }

        return store.page(FIELDS, filters.toString(), "d.id DESC",
                params, DOCUMENT, page, size);
    }

    public AdminKnowledgeDetailResponse detail(long id) {
        var params = new MapSqlParameterSource("embeddingModel", embeddingModel)
                .addValue("id", id);

        return named.query(
                "SELECT " + FIELDS + ", d.content " + FROM + " AND d.id=:id",
                params,
                (rs, rowNum) -> new AdminKnowledgeDetailResponse(
                        DOCUMENT.mapRow(rs, rowNum),
                        rs.getString("content")))
                .stream()
                .findFirst()
                .orElseThrow(() -> missing("知识文档不存在"));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminKnowledgeDocumentResponse status(long actor, long id, AdminKnowledgeStatus status, String reason,
            String trace) {
        store.lockOperator(actor);
        if (jdbc.query("SELECT d.id " + FROM + " AND d.id=? FOR UPDATE", (rs, row) -> rs.getLong(1), id).isEmpty()) {
            throw missing("知识文档不存在");
        }
        var before = detail(id).document();
        if (before.status().equals(status.name()))
            return before;
        if (status == AdminKnowledgeStatus.PUBLISHED
                && (before.chunkCount() == 0 || before.sourceUrl() == null || before.sourceUrl().isBlank())) {
            throw conflict("KNOWLEDGE_NOT_READY", "公开发布需要来源链接和已建索引的摘要");
        }
        jdbc.update("UPDATE knowledge_document SET status=? WHERE id=?", status.name(), id);
        store.audit(actor, "UPDATE_KNOWLEDGE_STATUS", "KNOWLEDGE_DOCUMENT", Long.toString(id), trace,
                Map.of("before", before.status(), "after", status.name(), "reason", reason.strip()));
        return detail(id).document();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminKnowledgeDocumentResponse createDraft(
            long actor,
            CreateKnowledgeDocumentRequest input,
            String trace) {
        String markdown = input.markdown();
        var chunks = chunker.split(markdown);
        if (chunks.isEmpty()) {
            throw invalid("Markdown 至少需要一段正文");
        }

        store.lockOperator(actor);

        boolean sourceExists = !jdbc.query("""
                     SELECT id FROM knowledge_source
                WHERE id = ? AND source_type = 'PUBLIC_WEB'
                    """, (rs, row) -> rs.getLong("id"), input.sourceId()).isEmpty();

        if (!sourceExists) {
            throw missing("公开知识来源不存在");
        }

        long documentId = insertDraft(input, sha256(markdown));

        jdbc.batchUpdate("""
                INSERT INTO knowledge_chunk
                    (document_id, chunk_no, content, content_hash, metadata_json, status)
                VALUES (?, ?, ?, ?, JSON_OBJECT('heading', ?), 'INDEXED')
                """, chunks.stream().map(chunk -> new Object[] {
                documentId,
                chunk.chunkNo(),
                chunk.content(),
                sha256(chunk.content()),
                chunk.heading()
        }).toList());

        store.audit(actor, "CREATE_KNOWLEDGE_DOCUMENT", "KNOWLEDGE_DOCUMENT",
                Long.toString(documentId), trace,
                Map.of(
                        "status", "DRAFT",
                        "sourceId", input.sourceId(),
                        "chunkCount", chunks.size()));

        return detail(documentId).document();

    }

    public List<AdminKnowledgeSourceResponse> listSources() {
        return jdbc.query("""
                SELECT id, source_name, source_url
                FROM knowledge_source
                WHERE source_type = 'PUBLIC_WEB'
                ORDER BY source_name, id
                """, (rs, rowNum) -> new AdminKnowledgeSourceResponse(
                rs.getLong("id"),
                rs.getString("source_name"),
                rs.getString("source_url")));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminKnowledgeSourceResponse createSource(long actor, CreateKnowledgeSourceRequest input, String trace) {
        String name = input.sourceName().strip();
        String url = checkedSourceUrl(input.sourceUrl());

        // 管理操作锁让同一链接的查重和插入串行执行。
        store.lockOperator(actor);
        boolean exists = !jdbc.query("""
                SELECT id FROM knowledge_source
                WHERE source_type = 'PUBLIC_WEB'
                  AND CAST(source_url AS BINARY) = CAST(? AS BINARY)
                LIMIT 1
                """, (rs, rowNum) -> rs.getLong("id"), url).isEmpty();
        if (exists) {
            throw conflict("KNOWLEDGE_SOURCE_DUPLICATE", "该来源链接已存在，请选择已有来源");
        }

        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO knowledge_source (source_name, source_type, source_url)
                    VALUES (?, 'PUBLIC_WEB', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, name);
            statement.setString(2, url);
            return statement;
        }, keys);
        Number id = keys.getKey();
        if (id == null) {
            throw new IllegalStateException("创建知识来源后未取得主键");
        }
        store.audit(actor, "CREATE_KNOWLEDGE_SOURCE", "KNOWLEDGE_SOURCE", id.toString(), trace,
                Map.of("sourceName", name));
        return new AdminKnowledgeSourceResponse(id.longValue(), name, url);
    }

    private static String checkedSourceUrl(String value) {
        String url = value.strip();
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException failure) {
            throw invalid("请输入不含账号信息的完整 HTTP 或 HTTPS 链接");
        }
        String scheme = uri.getScheme();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() > 65535) {
            throw invalid("请输入不含账号信息的完整 HTTP 或 HTTPS 链接");
        }
        return url;
    }

    private long insertDraft(CreateKnowledgeDocumentRequest input, String contentHash) {
        var keys = new GeneratedKeyHolder();

        try {
            jdbc.update(connection -> {
                var statement = connection.prepareStatement("""
                        INSERT INTO knowledge_document
                            (source_id, title, document_type, content, content_hash, version, status)
                        VALUES (?, ?, ?, ?, ?, ?, 'DRAFT')
                        """, Statement.RETURN_GENERATED_KEYS);

                statement.setLong(1, input.sourceId());
                statement.setString(2, input.title().strip());
                statement.setString(3, input.documentType().strip());
                statement.setString(4, input.markdown());
                statement.setString(5, contentHash);
                statement.setString(6, input.version().strip());

                return statement;
            }, keys);
        } catch (DuplicateKeyException e) {
            throw conflict("KNOWLEDGE_DOCUMENT_DUPLICATE", "相同正文和版本的知识文档已存在");
        }

        Number id = keys.getKey();
        if (id == null) {
            throw new IllegalStateException("创建知识文档后未取得主键");
        }
        return id.longValue();
    }

    private static String sha256(String content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 Java 环境不支持 SHA-256", e);
        }
    }
}
