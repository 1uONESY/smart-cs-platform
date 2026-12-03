package com.luonesy.cs.filter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SensitiveWordFilterTest {

    private SensitiveWordFilter filter;

    @BeforeEach
    void setUp() {
        filter = new SensitiveWordFilter();
        filter.load(); // 手动触发，读 classpath 的 sensitive-words.txt
    }

    @Test
    void loadsWordList() {
        assertTrue(filter.wordCount() > 0);
    }

    @Test
    void detectsSensitiveWord() {
        assertTrue(filter.contains("这是诈骗信息"));
        assertTrue(filter.contains("网络赌博"));
    }

    @Test
    void cleanTextPassesThrough() {
        String text = "你好，请问退款多久到账";
        assertEquals(text, filter.filter(text));
    }

    @Test
    void hitWordMaskedWithStars() {
        assertEquals("这是**", filter.filter("这是诈骗"));
    }

    @Test
    void firstHitReturnsWord() {
        assertEquals("诈骗", filter.firstHit("小心诈骗！"));
    }
}
