package com.luonesy.cs.chat;

import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * 最原始的占位实现，仅供单测/对照，正常运行时由 LlmChatService（@Primary）接管。
 */
@Service
public class EchoChatService implements ChatService {

    @Override
    public void stream(String sessionId, long userId, String content,
                       Consumer<String> onDelta, Runnable onDone, Consumer<String> onError) {
        try {
            String reply = "收到：「" + content + "」\n\n"
                    + "当前是阶段 1 的回声模式（还没有接大模型）。"
                    + "等配置了 DeepSeek API Key，这里就会变成真实的流式回答。";
            for (char ch : reply.toCharArray()) {
                onDelta.accept(String.valueOf(ch));
                Thread.sleep(18);
            }
            onDone.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            onError.accept("生成被中断");
        } catch (Exception e) {
            onError.accept(e.getMessage());
        }
    }
}
