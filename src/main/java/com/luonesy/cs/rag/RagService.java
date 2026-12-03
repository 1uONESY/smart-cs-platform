package com.luonesy.cs.rag;

import com.luonesy.cs.chat.LlmChatService;
import com.luonesy.cs.config.RagProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * RAG 五步链路：切块 → 向量化 → 入库 → 检索 → 拼 Prompt。
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private final RagProperties props;
    private final EmbeddingModel embeddingModel;
    private final VectorStore vectorStore;

    public RagService(RagProperties props, EmbeddingModel embeddingModel, VectorStore vectorStore) {
        this.props = props;
        this.embeddingModel = embeddingModel;
        this.vectorStore = vectorStore;
    }

    /** 启动时把 classpath:kb/*.md 全部切块入库 */
    @PostConstruct
    public void ingest() {
        vectorStore.clear();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        String pattern = props.kbDir().endsWith("/") ? props.kbDir() + "*.md" : props.kbDir() + "/*.md";
        try {
            Resource[] resources = resolver.getResources(pattern);
            int docCount = 0;
            for (Resource res : resources) {
                String filename = res.getFilename() == null ? "unknown" : res.getFilename();
                String content = new String(res.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                List<String> chunks = DocumentSplitter.split(content, props.chunkSize(), props.chunkOverlap());
                for (String chunk : chunks) {
                    vectorStore.add(filename, chunk, embeddingModel.embed(chunk));
                }
                docCount++;
                log.info("知识库入库: {} 切成 {} 块", filename, chunks.size());
            }
            log.info("RAG 初始化完成: {} 篇文档 / {} 个块 / {} 维向量",
                    docCount, vectorStore.size(), embeddingModel.dimension());
        } catch (Exception e) {
            log.warn("知识库加载失败（不影响启动，回答将退化为无资料模式）: {}", e.getMessage());
        }
    }

    public List<VectorStore.Hit> search(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        return vectorStore.search(embeddingModel.embed(query), props.topK(), props.minScore());
    }

    public int chunkCount() {
        return vectorStore.size();
    }

    /**
     * 把检索结果拼进 system prompt，并明确约束"资料里没有就说不知道"来抑制幻觉。
     */
    public String buildSystemPrompt(String userQuery) {
        List<VectorStore.Hit> hits = search(userQuery);
        StringBuilder sb = new StringBuilder(LlmChatService.BASE_SYSTEM_PROMPT);

        if (hits.isEmpty()) {
            sb.append("\n【知识库】本次没有检索到相关资料。")
                    .append("涉及具体政策、时效、金额的问题，不要猜，直接说明需要人工核实，并建议用户说「转人工」。");
            return sb.toString();
        }

        sb.append("\n【知识库资料】以下内容检索自公司知识库，回答时必须优先依据它们，不要用自己的常识覆盖：\n");
        int i = 1;
        for (VectorStore.Hit h : hits) {
            sb.append("[").append(i++).append("] ").append(h.doc()).append("：").append(h.content()).append("\n");
        }
        sb.append("\n如果资料里没有答案，明确告诉用户「我这边没有查到相关信息」，不要编造。");
        return sb.toString();
    }
}
