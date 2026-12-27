package com.qualipilot.web.controller;

import com.qualipilot.common.result.Result;
import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.rag.service.KnowledgeBaseService;
import com.qualipilot.web.dto.WebRequests.KnowledgeIngestReq;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "5. 数据标准与故障案例 RAG 知识库")
@RestController
@RequestMapping("/api/v1/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeBaseService knowledgeBaseService;

    @Operation(summary = "导入 Markdown 格式的数据标准文档或历史故障复盘 Playbook")
    @PostMapping("/ingest")
    public Result<Map<String, Object>> ingest(@Valid @RequestBody KnowledgeIngestReq req) {
        int chunks = knowledgeBaseService.ingestMarkdown(
                req.getKbType(), req.getDocCode(), req.getTitle(), req.getMarkdownContent(), req.getMetadata());
        return Result.ok(Map.of("docCode", req.getDocCode(), "chunksIngested", chunks));
    }

    @Operation(summary = "混合检索测试（PGVector + 全文检索 + RRF 融合）")
    @GetMapping("/search")
    public Result<List<KnowledgeChunk>> search(
            @RequestParam(defaultValue = "DATA_STANDARD") String kbType,
            @RequestParam String query,
            @RequestParam(defaultValue = "5") int topK) {
        return Result.ok(knowledgeBaseService.hybridSearch(kbType, query, topK));
    }
}
