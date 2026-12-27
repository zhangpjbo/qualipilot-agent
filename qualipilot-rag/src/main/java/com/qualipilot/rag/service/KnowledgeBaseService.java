package com.qualipilot.rag.service;

import com.qualipilot.rag.model.KnowledgeChunk;

import java.util.List;
import java.util.Map;

/**
 * 数据标准与故障复盘混合检索服务接口
 */
public interface KnowledgeBaseService {

    /**
     * 导入并切片向量化一篇文档（支持数据标准文档或历史故障 Playbook）
     */
    int ingestMarkdown(String kbType, String docCode, String title, String markdownContent, Map<String, Object> metadata);

    /**
     * 混合检索（PGVector 语义检索 + PostgreSQL 全文/关键词检索 + RRF 倒数排名融合）
     */
    List<KnowledgeChunk> hybridSearch(String kbType, String query, int topK);
}
