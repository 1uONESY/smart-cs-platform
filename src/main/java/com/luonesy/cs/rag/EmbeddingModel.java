package com.luonesy.cs.rag;

/**
 * 向量化接口。入库和查询必须用同一个实现，维度必须一致，否则相似度算不出来。
 */
public interface EmbeddingModel {

    float[] embed(String text);

    int dimension();
}
