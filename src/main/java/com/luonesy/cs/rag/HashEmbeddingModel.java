package com.luonesy.cs.rag;

import org.springframework.stereotype.Component;

/**
 * 轻量中文向量化：字符 n-gram + 特征哈希 + L2 归一化。
 *
 * 为什么不用 bge / m3e：
 * 那些需要另起 Python 服务或下载几百 MB 模型，本地跑不动也部署不动。
 * 这里用「特征哈希」把 n-gram 映射到固定 512 维，检索靠余弦相似度，
 * 对"退货多久到账""发什么快递"这类关键词密集的客服问题效果足够。
 * 工程上 EmbeddingModel 是接口，换成真正的 bge 只要换一个 Bean。
 */
@Component
public class HashEmbeddingModel implements EmbeddingModel {

    public static final int DIM = 512;

    @Override
    public float[] embed(String text) {
        float[] vector = new float[DIM];
        String normalized = normalize(text);
        for (int i = 0; i < normalized.length(); i++) {
            // 单字权重低一些，保证短查询也能召回
            hashAdd(vector, String.valueOf(normalized.charAt(i)), 0.35f);
            if (i + 1 < normalized.length()) {
                // 二元组是主力特征，"退货""退款""快递"这类词才有区分度
                hashAdd(vector, normalized.substring(i, i + 2), 1.0f);
            }
        }
        l2Normalize(vector);
        return vector;
    }

    @Override
    public int dimension() {
        return DIM;
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toLowerCase().toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void hashAdd(float[] vector, String gram, float weight) {
        int idx = (gram.hashCode() & 0x7fffffff) % DIM;
        vector[idx] += weight;
    }

    private void l2Normalize(float[] v) {
        double sum = 0;
        for (float x : v) {
            sum += (double) x * x;
        }
        if (sum == 0) {
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < v.length; i++) {
            v[i] /= norm;
        }
    }
}
