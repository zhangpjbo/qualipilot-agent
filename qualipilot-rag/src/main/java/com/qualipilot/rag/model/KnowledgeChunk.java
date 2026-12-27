package com.qualipilot.rag.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 知识库检索切片模型
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeChunk {

    private Long id;
    /** DATA_STANDARD / INCIDENT_PLAYBOOK */
    private String kbType;
    private String docCode;
    private String title;
    private String content;
    private Map<String, Object> metadata;
    /** RRF 混合检索综合得分 */
    private double score;
}
