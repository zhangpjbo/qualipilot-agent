package com.qualipilot.rag.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.rag.chunker.MarkdownDocumentChunker;
import com.qualipilot.rag.chunker.MarkdownDocumentChunker.ChunkSection;
import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.rag.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合 RAG 检索实现（PGVector 语义召回 + PostgreSQL 关键词召回 + RRF 融合）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseServiceImpl implements KnowledgeBaseService {

    private static final double RRF_K = 60.0;

    private final JdbcTemplate jdbcTemplate;
    private final MarkdownDocumentChunker chunker;
    private final ObjectProvider<EmbeddingModel> embeddingModelProvider;

    @Value("${qualipilot.rag.embedding-enabled:false}")
    private boolean embeddingEnabled;

    @Override
    public int ingestMarkdown(String kbType, String docCode, String title, String markdownContent, Map<String, Object> metadata) {
        List<ChunkSection> sections = chunker.split(title, markdownContent);
        if (sections.isEmpty()) {
            return 0;
        }

        // 同 docCode 幂等覆盖导入
        jdbcTemplate.update("DELETE FROM dq_knowledge_chunk WHERE kb_type = ? AND doc_code = ?", kbType, docCode);

        String metaJson = JsonUtil.toJson(metadata == null ? Map.of() : metadata);
        int count = 0;
        for (ChunkSection section : sections) {
            String vectorLiteral = tryComputeVectorLiteral(section.title() + "\n" + section.content());
            if (vectorLiteral != null) {
                jdbcTemplate.update("""
                        INSERT INTO dq_knowledge_chunk (kb_type, doc_code, title, content, metadata_json, embedding)
                        VALUES (?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS vector))
                        """, kbType, docCode, section.title(), section.content(), metaJson, vectorLiteral);
            } else {
                jdbcTemplate.update("""
                        INSERT INTO dq_knowledge_chunk (kb_type, doc_code, title, content, metadata_json)
                        VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                        """, kbType, docCode, section.title(), section.content(), metaJson);
            }
            count++;
        }
        log.info("知识库导入完成 kbType={}, docCode={}, chunks={}", kbType, docCode, count);
        return count;
    }

    @Override
    public List<KnowledgeChunk> hybridSearch(String kbType, String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int safeTopK = Math.min(Math.max(topK, 1), 15);
        int recallLimit = safeTopK * 3;

        List<KnowledgeChunk> keywordHits = searchByKeyword(kbType, query, recallLimit);
        List<KnowledgeChunk> vectorHits = searchByVector(kbType, query, recallLimit);

        // RRF (Reciprocal Rank Fusion) 倒数排名融合
        Map<Long, KnowledgeChunk> chunkMap = new HashMap<>();
        Map<Long, Double> rrfScores = new HashMap<>();

        for (int i = 0; i < keywordHits.size(); i++) {
            KnowledgeChunk c = keywordHits.get(i);
            chunkMap.put(c.getId(), c);
            rrfScores.merge(c.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < vectorHits.size(); i++) {
            KnowledgeChunk c = vectorHits.get(i);
            chunkMap.putIfAbsent(c.getId(), c);
            rrfScores.merge(c.getId(), 1.2 / (RRF_K + i + 1), Double::sum);
        }

        List<KnowledgeChunk> merged = new ArrayList<>();
        for (Map.Entry<Long, Double> entry : rrfScores.entrySet()) {
            KnowledgeChunk chunk = chunkMap.get(entry.getKey());
            chunk.setScore(Math.round(entry.getValue() * 10000.0) / 10000.0);
            merged.add(chunk);
        }
        merged.sort(Comparator.comparingDouble(KnowledgeChunk::getScore).reversed());
        return merged.size() > safeTopK ? merged.subList(0, safeTopK) : merged;
    }

    private List<KnowledgeChunk> searchByKeyword(String kbType, String query, int limit) {
        // 兼容中英文混合检索：tsvector 全文匹配 + ILIKE 子串兜底
        String[] tokens = query.trim().split("[\\s,，、_.-]+");
        StringBuilder likeCondition = new StringBuilder();
        List<Object> params = new ArrayList<>();
        params.add(kbType);
        params.add(query);
        for (String token : tokens) {
            if (token.length() >= 2) {
                if (!likeCondition.isEmpty()) {
                    likeCondition.append(" OR ");
                }
                likeCondition.append("title ILIKE ? OR content ILIKE ?");
                params.add("%" + token + "%");
                params.add("%" + token + "%");
            }
        }
        String extraClause = likeCondition.isEmpty() ? "FALSE" : likeCondition.toString();
        params.add(limit);

        String sql = String.format("""
                SELECT id, kb_type, doc_code, title, content, metadata_json::text AS metadata_text,
                       ts_rank(content_tsv, plainto_tsquery('simple', ?)) AS kw_score
                FROM dq_knowledge_chunk
                WHERE kb_type = ?
                  AND (content_tsv @@ plainto_tsquery('simple', ?) OR %s)
                ORDER BY kw_score DESC, id ASC
                LIMIT ?
                """, extraClause);

        // 调整参数顺序以匹配占位符
        List<Object> orderedParams = new ArrayList<>();
        orderedParams.add(query);
        orderedParams.add(kbType);
        orderedParams.add(query);
        for (int i = 2; i < params.size(); i++) {
            orderedParams.add(params.get(i));
        }

        return jdbcTemplate.query(sql, (rs, rowNum) -> KnowledgeChunk.builder()
                .id(rs.getLong("id"))
                .kbType(rs.getString("kb_type"))
                .docCode(rs.getString("doc_code"))
                .title(rs.getString("title"))
                .content(rs.getString("content"))
                .metadata(parseMeta(rs.getString("metadata_text")))
                .score(rs.getDouble("kw_score"))
                .build(), orderedParams.toArray());
    }

    private List<KnowledgeChunk> searchByVector(String kbType, String query, int limit) {
        String vectorLiteral = tryComputeVectorLiteral(query);
        if (vectorLiteral == null) {
            return List.of();
        }
        String sql = """
                SELECT id, kb_type, doc_code, title, content, metadata_json::text AS metadata_text,
                       1 - (embedding <=> CAST(? AS vector)) AS sim_score
                FROM dq_knowledge_chunk
                WHERE kb_type = ? AND embedding IS NOT NULL
                ORDER BY embedding <=> CAST(? AS vector)
                LIMIT ?
                """;
        try {
            return jdbcTemplate.query(sql, (rs, rowNum) -> KnowledgeChunk.builder()
                    .id(rs.getLong("id"))
                    .kbType(rs.getString("kb_type"))
                    .docCode(rs.getString("doc_code"))
                    .title(rs.getString("title"))
                    .content(rs.getString("content"))
                    .metadata(parseMeta(rs.getString("metadata_text")))
                    .score(rs.getDouble("sim_score"))
                    .build(), vectorLiteral, kbType, vectorLiteral, limit);
        } catch (Exception e) {
            log.warn("向量检索降级为纯关键词检索: {}", e.getMessage());
            return List.of();
        }
    }

    private String tryComputeVectorLiteral(String text) {
        if (!embeddingEnabled) {
            return null;
        }
        EmbeddingModel model = embeddingModelProvider.getIfAvailable();
        if (model == null) {
            return null;
        }
        try {
            float[] vec = model.embed(text);
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < vec.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(vec[i]);
            }
            sb.append(']');
            return sb.toString();
        } catch (Exception e) {
            log.warn("Embedding 生成失败，已降级: {}", e.getMessage());
            return null;
        }
    }

    private Map<String, Object> parseMeta(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return JsonUtil.fromJson(json, new TypeReference<>() {
        });
    }
}
