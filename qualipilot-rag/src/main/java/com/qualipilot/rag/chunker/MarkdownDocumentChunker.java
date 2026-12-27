package com.qualipilot.rag.chunker;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Markdown 语义切片器（按二级/三级标题优先切分，超长段落带滑动重叠窗口）
 */
@Component
public class MarkdownDocumentChunker {

    private static final int MAX_CHUNK_CHARS = 800;
    private static final int OVERLAP_CHARS = 100;

    public List<ChunkSection> split(String defaultTitle, String markdownContent) {
        if (markdownContent == null || markdownContent.isBlank()) {
            return List.of();
        }
        String[] lines = markdownContent.split("\\r?\\n");
        List<ChunkSection> sections = new ArrayList<>();

        String currentHeading = defaultTitle == null ? "未命名标准" : defaultTitle;
        StringBuilder buffer = new StringBuilder();

        for (String line : lines) {
            if (line.startsWith("# ") || line.startsWith("## ") || line.startsWith("### ")) {
                flushBuffer(sections, currentHeading, buffer);
                currentHeading = line.replaceFirst("^#{1,3}\\s+", "").trim();
            } else {
                buffer.append(line).append("\n");
            }
        }
        flushBuffer(sections, currentHeading, buffer);
        return sections;
    }

    private void flushBuffer(List<ChunkSection> sections, String heading, StringBuilder buffer) {
        String text = buffer.toString().trim();
        buffer.setLength(0);
        if (text.isEmpty()) {
            return;
        }
        if (text.length() <= MAX_CHUNK_CHARS) {
            sections.add(new ChunkSection(heading, text));
            return;
        }
        int start = 0;
        int part = 1;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + MAX_CHUNK_CHARS);
            sections.add(new ChunkSection(heading + " (Part " + part++ + ")", text.substring(start, end)));
            if (end == text.length()) {
                break;
            }
            start = Math.max(0, end - OVERLAP_CHARS);
        }
    }

    public record ChunkSection(String title, String content) {
    }
}
