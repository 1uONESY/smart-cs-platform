package com.luonesy.cs.chat;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * 阶段 1 占位实现：逐字回声，用来验证 WebSocket 双向通信和打字机效果。
 * 阶段 2 接上大模型后由 LlmChatService 通过 @Primary 顶替。
 */
@Service
@Primary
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
