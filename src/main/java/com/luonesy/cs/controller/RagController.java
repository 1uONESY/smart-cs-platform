package com.luonesy.cs.controller;

import com.luonesy.cs.rag.RagService;
import com.luonesy.cs.rag.VectorStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库调试接口：方便直接看检索命中了什么、分数多少。
 */
@RestController
@RequestMapping("/rag")
public class RagController {

    private final RagService ragService;

    public RagController(RagService ragService) {
        this.ragService = ragService;
    }

    @GetMapping("/search")
    public Map<String, Object> search(@RequestParam("q") String q,
                                      @RequestParam(value = "topK", defaultValue = "4") int topK) {
        List<VectorStore.Hit> hits = ragService.search(q);
        List<Map<String, Object>> items = hits.stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("doc", h.doc());
            m.put("score", Math.round(h.score() * 1000) / 1000.0);
            m.put("content", h.content());
            return m;
        }).toList();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("query", q);
        resp.put("count", items.size());
        resp.put("hits", items);
        return resp;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return Map.of("chunks", ragService.chunkCount());
    }
}
