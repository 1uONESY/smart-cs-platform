package com.luonesy.cs.chat;

import java.util.function.Consumer;

/**
 * 对话入口：阶段 1 是回声，阶段 2 换成大模型流式实现。
 */
public interface ChatService {

    /**
     * 流式生成回复。
     *
     * @param sessionId 业务会话 id
     * @param userId    当前用户
     * @param content   用户输入
     * @param onDelta   增量回调（每段文本推一次）
     * @param onDone    正常结束回调
     * @param onError   异常回调
     */
    void stream(String sessionId, long userId, String content,
                Consumer<String> onDelta, Runnable onDone, Consumer<String> onError);

    /** 用户主动停止或连接断开时，取消上游正在进行的请求（省 token） */
    default void cancel(String sessionId) {
    }
}
