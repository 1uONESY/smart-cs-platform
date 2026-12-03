package com.luonesy.cs.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存向量库。
 * 生产环境这块换成 Milvus / Elasticsearch，接口不变——检索逻辑是同一套余弦相似度。
 */
@Component
public class VectorStore {

    public record Chunk(String doc, String content, float[] vector) {
    }

    public record Hit(String doc, String content, double score) {
    }

    private final List<Chunk> chunks = new CopyOnWriteArrayList<>();

    public void clear() {
        chunks.clear();
    }

    public void add(String doc, String content, float[] vector) {
        chunks.add(new Chunk(doc, content, vector));
    }

    public int size() {
        return chunks.size();
    }

    /**
     * 余弦相似度 = 点积（向量已 L2 归一化）。topK 用最小堆维护，避免全量排序。
     */
    public List<Hit> search(float[] query, int topK, double minScore) {
        PriorityQueue<Hit> heap = new PriorityQueue<>(Comparator.comparingDouble(Hit::score));
        for (Chunk c : chunks) {
            double score = dot(query, c.vector());
            if (score < minScore) {
                continue;
            }
            heap.offer(new Hit(c.doc(), c.content(), score));
            if (heap.size() > topK) {
                heap.poll();
            }
        }
        List<Hit> result = new ArrayList<>(heap);
        result.sort(Comparator.comparingDouble(Hit::score).reversed());
        return result;
    }

    private double dot(float[] a, float[] b) {
        double sum = 0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }

    public List<Chunk> all() {
        return List.copyOf(chunks);
    }
}
