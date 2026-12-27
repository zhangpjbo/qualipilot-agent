package com.qualipilot.rag.chunker;

import com.qualipilot.rag.chunker.MarkdownDocumentChunker.ChunkSection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownDocumentChunkerTest {

    private final MarkdownDocumentChunker chunker = new MarkdownDocumentChunker();

    @Test
    @DisplayName("按 Markdown 二级标题正确切分企业数据标准文档")
    void shouldSplitByMarkdownHeadings() {
        String md = """
                # 企业数据标准
                ## STD-001 订单主键规范
                order_id 必须全局唯一且不可为空。
                ## STD-002 金额规范
                pay_amount 必须严格大于 0。
                """;
        List<ChunkSection> sections = chunker.split("默认标题", md);
        assertEquals(2, sections.size());
        assertEquals("STD-001 订单主键规范", sections.get(0).title());
        assertTrue(sections.get(0).content().contains("order_id"));
        assertEquals("STD-002 金额规范", sections.get(1).title());
    }

    @Test
    @DisplayName("超长章节应自动按滑动窗口切分为多个片段")
    void shouldSplitOversizedSectionWithOverlap() {
        String longBody = "## STD-LONG 超长规范\n" + "数据质量规则约束说明。".repeat(120);
        List<ChunkSection> sections = chunker.split("测试", longBody);
        assertTrue(sections.size() >= 2);
        assertTrue(sections.get(0).title().contains("Part 1"));
    }
}
