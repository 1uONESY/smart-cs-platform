package com.luonesy.cs.filter;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 敏感词过滤（DFA 前缀树）。
 *
 * 为什么不用正则逐个 replace：词表一大，N 个词 × 全文扫描就是 O(N*M)。
 * Trie 把词表压成一棵树，一次扫描 O(n) 就能同时匹配所有词，和词表大小无关。
 */
@Component
public class SensitiveWordFilter {

    private static final Logger log = LoggerFactory.getLogger(SensitiveWordFilter.class);
    private static final char MASK = '*';

    private static final class Node {
        final Map<Character, Node> children = new HashMap<>();
        boolean end;
    }

    private final Node root = new Node();
    private int wordCount;

    @PostConstruct
    public void load() {
        ClassPathResource resource = new ClassPathResource("sensitive-words.txt");
        if (!resource.exists()) {
            log.warn("未找到 sensitive-words.txt，敏感词过滤不生效");
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String word = line.trim();
                if (word.isEmpty() || word.startsWith("#")) {
                    continue;
                }
                addWord(word.toLowerCase());
                wordCount++;
            }
            log.info("敏感词库加载完成: {} 个词", wordCount);
        } catch (Exception e) {
            log.warn("敏感词库加载失败: {}", e.getMessage());
        }
    }

    private void addWord(String word) {
        Node node = root;
        for (char c : word.toCharArray()) {
            node = node.children.computeIfAbsent(c, k -> new Node());
        }
        node.end = true;
    }

    /** 命中的第一个敏感词，没有返回 null */
    public String firstHit(String text) {
        if (text == null || text.isEmpty() || wordCount == 0) {
            return null;
        }
        String lower = text.toLowerCase();
        for (int i = 0; i < lower.length(); i++) {
            Node node = root;
            for (int j = i; j < lower.length(); j++) {
                node = node.children.get(lower.charAt(j));
                if (node == null) {
                    break;
                }
                if (node.end) {
                    return text.substring(i, j + 1);
                }
            }
        }
        return null;
    }

    public boolean contains(String text) {
        return firstHit(text) != null;
    }

    /** 把命中的词替换成等长 *，保持文本长度和阅读节奏不变 */
    public String filter(String text) {
        if (text == null || text.isEmpty() || wordCount == 0) {
            return text;
        }
        String lower = text.toLowerCase();
        char[] chars = text.toCharArray();
        boolean changed = false;
        for (int i = 0; i < lower.length(); i++) {
            Node node = root;
            for (int j = i; j < lower.length(); j++) {
                node = node.children.get(lower.charAt(j));
                if (node == null) {
                    break;
                }
                if (node.end) {
                    for (int k = i; k <= j; k++) {
                        chars[k] = MASK;
                    }
                    i = j;
                    changed = true;
                    break;
                }
            }
        }
        return changed ? new String(chars) : text;
    }

    public List<String> findAll(String text) {
        List<String> hits = new ArrayList<>();
        if (text == null || wordCount == 0) {
            return hits;
        }
        String lower = text.toLowerCase();
        for (int i = 0; i < lower.length(); i++) {
            Node node = root;
            for (int j = i; j < lower.length(); j++) {
                node = node.children.get(lower.charAt(j));
                if (node == null) {
                    break;
                }
                if (node.end) {
                    hits.add(text.substring(i, j + 1));
                    i = j;
                    break;
                }
            }
        }
        return hits;
    }

    public int wordCount() {
        return wordCount;
    }
}
