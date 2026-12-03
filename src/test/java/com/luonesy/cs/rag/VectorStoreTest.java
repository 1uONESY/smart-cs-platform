package com.luonesy.cs.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VectorStoreTest {

    private final VectorStore store = new VectorStore();
    private final HashEmbeddingModel embed = new HashEmbeddingModel();

    private void add(String doc, String content) {
        store.add(doc, content, embed.embed(content));
    }

    @Test
    void similarContentRanksFirst() {
        add("a", "退货多久能到账");
        add("b", "发什么快递");
        List<VectorStore.Hit> hits = store.search(embed.embed("退货多久到账"), 4, 0.0);
        assertFalse(hits.isEmpty());
        assertEquals("a", hits.get(0).doc());
    }

    @Test
    void topKLimitsResultSize() {
        add("a", "退款政策");
        add("b", "退货流程");
        add("c", "发票问题");
        add("d", "物流查询");
        List<VectorStore.Hit> hits = store.search(embed.embed("退款"), 2, 0.0);
        assertTrue(hits.size() <= 2);
    }

    @Test
    void highThresholdFiltersEverything() {
        add("a", "退货退款政策说明");
        List<VectorStore.Hit> hits = store.search(embed.embed("退货"), 4, 1.0);
        assertTrue(hits.isEmpty());
    }

    @Test
    void scoresAreSortedDescending() {
        add("a", "退货多久能到账");
        add("b", "发什么快递");
        add("c", "退款怎么操作");
        List<VectorStore.Hit> hits = store.search(embed.embed("退货多久到账"), 4, 0.0);
        for (int i = 1; i < hits.size(); i++) {
            assertTrue(hits.get(i - 1).score() >= hits.get(i).score());
        }
    }
}
