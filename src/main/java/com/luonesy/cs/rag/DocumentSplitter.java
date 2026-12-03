package com.luonesy.cs.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档切块。块太大检索不精确，块太小语义不完整，块间留重叠避免把一句话劈断。
 */
public final class DocumentSplitter {

    private DocumentSplitter() {
    }

    public static List<String> split(String text, int size, int overlap) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }
        String s = text.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();

        // 先按 Markdown 标题分节：一节就是一个语义单元，检索精度比整篇滑动窗口高得多
        String[] sections = s.split("(?=\\n#{2,3} )");
        for (String section : sections) {
            String sec = section.trim();
            if (sec.isEmpty()) {
                continue;
            }
            if (sec.length() <= size) {
                chunks.add(sec);
            } else {
                chunks.addAll(slidingWindow(sec, size, overlap));
            }
        }
        return chunks;
    }

    /** 超长小节再用滑动窗口切，并回退到最近的句末标点 */
    private static List<String> slidingWindow(String text, int size, int overlap) {
        List<String> chunks = new ArrayList<>();
        int step = Math.max(1, size - overlap);
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + size);
            if (end < text.length()) {
                for (int i = end; i > start + size / 2; i--) {
                    char c = text.charAt(i - 1);
                    if (c == '。' || c == '！' || c == '？' || c == '；' || c == '\n') {
                        end = i;
                        break;
                    }
                }
            }
            String chunk = text.substring(start, Math.max(end, start + 1)).trim();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end >= text.length()) {
                break;
            }
            start = Math.max(start + 1, end - overlap);
        }
        return chunks;
    }
}
