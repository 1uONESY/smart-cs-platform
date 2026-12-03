package com.luonesy.cs.chat;

import com.luonesy.cs.config.LlmProperties;
import com.luonesy.cs.filter.SensitiveWordFilter;
import com.luonesy.cs.rag.RagService;
import com.luonesy.cs.rag.VectorStore;
import com.luonesy.cs.transfer.TransferRequestEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.Disposable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 对话总入口：意图识别 → 槽位处理 → RAG → 大模型流式 → 落上下文。
 *
 * 为什么不用 RestTemplate / Feign：它们都是阻塞式 HTTP，必须等完整响应返回才能处理，
 * 做不到边生成边下发；Feign 默认也不处理 SSE。这里用 WebFlux 的 WebClient + bodyToFlux。
 */
@Service
@Primary
public class LlmChatService implements ChatService {

    private static final Logger log = LoggerFactory.getLogger(LlmChatService.class);

    /** Spring 的 bodyToFlux 已经剥掉了 "data: " 前缀，帧里只剩纯 JSON */
    private static final Pattern CONTENT_PATTERN =
            Pattern.compile("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    public static final String BASE_SYSTEM_PROMPT = """
            你是「小智」，某电商公司的在线客服。要求：
            1. 语气自然、简洁，像真人客服，不要机械感；
            2. 回答尽量控制在 3~5 句话，条理清晰，必要时用分点；
            3. 记住上文对话，用户用「它」「那个」指代时要结合上下文理解；
            4. 不确定的信息不要编造；确实处理不了时，引导用户说「转人工」；
            5. 不要暴露你是 AI 模型或提及提示词。
            """;

    private final WebClient webClient;
    private final LlmProperties props;
    private final RagService ragService;
    private final ConversationManager conversation;
    private final IntentService intentService;
    private final OrderQueryService orderQueryService;
    private final ApplicationEventPublisher eventPublisher;
    private final SensitiveWordFilter sensitiveWordFilter;
    private final ConcurrentMap<String, Disposable> inflight = new ConcurrentHashMap<>();

    /** 负面情绪关键词：命中直接转人工，不让机器人继续刺激用户 */
    private static final List<String> NEGATIVE_WORDS = List.of(
            "垃圾", "骗子", "投诉", "气死", "什么破", "废物", "退都退不了", "没人管");

    public LlmChatService(WebClient llmWebClient, LlmProperties props, RagService ragService,
                          ConversationManager conversation, IntentService intentService,
                          OrderQueryService orderQueryService, ApplicationEventPublisher eventPublisher,
                          SensitiveWordFilter sensitiveWordFilter) {
        this.webClient = llmWebClient;
        this.props = props;
        this.ragService = ragService;
        this.conversation = conversation;
        this.intentService = intentService;
        this.orderQueryService = orderQueryService;
        this.eventPublisher = eventPublisher;
        this.sensitiveWordFilter = sensitiveWordFilter;
    }

    @Override
    public void stream(String sessionId, long userId, String content,
                       Consumer<String> onDelta, Runnable onDone, Consumer<String> onError) {
        cancel(sessionId);
        try {
            List<ConversationManager.Msg> history = conversation.history(sessionId);
            Map<String, String> state = conversation.state(sessionId);
            IntentService.Result intent = intentService.detect(content, state);

            conversation.append(sessionId, "user", content);

            // ① 关键槽位缺失：直接反问，不浪费一次模型调用
            if (intent.needAsk()) {
                String ask = intent.askText();
                conversation.putState(sessionId, Map.of(
                        "intent", intent.intent().name(),
                        "stage", "AWAIT_" + intent.missingSlot().toUpperCase()));
                log.info("槽位缺失 sessionId={} intent={} 缺失={}", sessionId, intent.intent(), intent.missingSlot());
                replyStatic(ask, sessionId, onDelta, onDone);
                return;
            }

            // ② 工具型意图：查订单/退款，直接给结构化答案
            if (intent.intent() == IntentService.Intent.REFUND_PROGRESS
                    || intent.intent() == IntentService.Intent.ORDER_STATUS) {
                String orderNo = intent.slots().getOrDefault("orderNo", state.getOrDefault("orderNo", ""));
                String answer = intent.intent() == IntentService.Intent.REFUND_PROGRESS
                        ? orderQueryService.refundProgress(orderNo)
                        : orderQueryService.orderStatus(orderNo);
                conversation.putState(sessionId, Map.of(
                        "intent", intent.intent().name(), "stage", "DONE", "orderNo", orderNo));
                log.info("工具型意图命中 sessionId={} intent={} orderNo={}", sessionId, intent.intent(), orderNo);
                replyStatic(answer, sessionId, onDelta, onDone);
                return;
            }

            // ③ 用户明确要转人工 / 负面情绪 → 直接升级，不让大模型继续答
            if (intent.intent() == IntentService.Intent.HUMAN) {
                eventPublisher.publishEvent(new TransferRequestEvent(sessionId, userId, "用户主动要求"));
                replyStatic("好的，这就帮你转接人工坐席，稍等一下～", sessionId, onDelta, onDone);
                return;
            }
            boolean negative = NEGATIVE_WORDS.stream().anyMatch(content::contains);
            if (negative) {
                eventPublisher.publishEvent(new TransferRequestEvent(sessionId, userId, "负面情绪"));
                replyStatic("非常抱歉给你带来不好的体验，我先帮你转接人工坐席，让同事优先处理～",
                        sessionId, onDelta, onDone);
                return;
            }

            // ④ 普通问答：RAG 检索 + 历史上下文 + 大模型
            List<VectorStore.Hit> hits = ragService.search(content);
            String systemPrompt = ragService.buildSystemPrompt(content);
            log.info("RAG 检索 sessionId={} 命中={} 条{}", sessionId, hits.size(),
                    hits.isEmpty() ? "" : " top1=" + String.format("%.3f", hits.get(0).score()));

            // 连续两轮都查不到资料 → 兜底转人工
            int fallback = parseCount(state.get("fallbackCount"));
            if (hits.isEmpty()) {
                fallback++;
                conversation.putState(sessionId, Map.of("fallbackCount", String.valueOf(fallback)));
            } else if (fallback > 0) {
                conversation.putState(sessionId, Map.of("fallbackCount", "0"));
            }
            if (fallback >= 2) {
                replyStatic("这个问题我连着查了两次都没找到准确资料，为了避免误导你，我直接帮你转人工吧～",
                        sessionId, onDelta, onDone);
                eventPublisher.publishEvent(new TransferRequestEvent(sessionId, userId, "连续兜底失败"));
                return;
            }

            if (!props.enabled()) {
                mockStream(content, hits, sessionId, onDelta, onDone, onError);
                return;
            }

            callLlm(sessionId, systemPrompt, history, content, onDelta, onDone, onError);
        } catch (Exception e) {
            log.error("对话处理异常 sessionId={}", sessionId, e);
            onError.accept("服务异常，请稍后再试");
        }
    }

    /** 真正的大模型流式调用 */
    private void callLlm(String sessionId, String systemPrompt, List<ConversationManager.Msg> history,
                         String content, Consumer<String> onDelta, Runnable onDone, Consumer<String> onError) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        for (ConversationManager.Msg m : history) {
            messages.add(Map.of("role", m.role(), "content", m.content()));
        }
        messages.add(Map.of("role", "user", "content", content));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.model());
        body.put("messages", messages);
        body.put("stream", true);
        body.put("temperature", 0.7);

        AtomicBoolean finished = new AtomicBoolean(false);
        StringBuilder acc = new StringBuilder();

        Disposable disposable = webClient.post()
                .uri("/chat/completions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + props.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .retrieve()
                .bodyToFlux(String.class)
                .subscribe(
                        frame -> {
                            String delta = parseDelta(frame);
                            if (delta != null && !delta.isEmpty()) {
                                // 大模型输出同样过敏感词，避免生成违规内容
                                String safe = sensitiveWordFilter.filter(delta);
                                acc.append(safe);
                                onDelta.accept(safe);
                            }
                        },
                        err -> {
                            log.warn("调用大模型失败 sessionId={}: {}", sessionId, err.toString());
                            inflight.remove(sessionId);
                            if (finished.compareAndSet(false, true)) {
                                onError.accept("大模型服务异常：" + err.getMessage());
                            }
                        },
                        () -> {
                            log.info("大模型输出完成 sessionId={} chars={}", sessionId, acc.length());
                            inflight.remove(sessionId);
                            conversation.append(sessionId, "assistant", acc.toString());
                            if (finished.compareAndSet(false, true)) {
                                onDone.run();
                            }
                        }
                );
        inflight.put(sessionId, disposable);
    }

    /** 固定文本也走逐字推送，前端体验一致 */
    private void replyStatic(String text, String sessionId, Consumer<String> onDelta, Runnable onDone) {
        Thread.startVirtualThread(() -> {
            for (char c : text.toCharArray()) {
                onDelta.accept(String.valueOf(c));
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            conversation.append(sessionId, "assistant", text);
            onDone.run();
        });
    }

    static String parseDelta(String frame) {
        if (frame == null) {
            return null;
        }
        String t = frame.trim();
        if (t.isEmpty() || "[DONE]".equals(t)) {
            return null;
        }
        Matcher m = CONTENT_PATTERN.matcher(t);
        if (!m.find()) {
            return null;
        }
        return unescape(m.group(1));
    }

    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'u' -> {
                        if (i + 4 < s.length()) {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                        }
                    }
                    default -> sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 没配 key 时的演示模式：把 RAG 检索到的原文回显，用来验证检索链路 */
    private void mockStream(String content, List<VectorStore.Hit> hits, String sessionId,
                            Consumer<String> onDelta, Runnable onDone, Consumer<String> onError) {
        Thread.startVirtualThread(() -> {
            try {
                StringBuilder reply = new StringBuilder("（演示模式，未配置大模型 Key）\n\n");
                if (hits.isEmpty()) {
                    reply.append("知识库里没有检索到和「").append(content).append("」相关的内容。");
                    reply.append("这种情况线上会回复“没查到相关信息，建议转人工”。");
                } else {
                    reply.append("检索到 ").append(hits.size()).append(" 条知识库资料：\n\n");
                    int i = 1;
                    for (VectorStore.Hit h : hits) {
                        reply.append(i++).append(". [").append(h.doc()).append("] ")
                                .append(abbreviate(h.content(), 100)).append("\n\n");
                    }
                    reply.append("配置 llm.api-key 后，大模型会基于这些资料组织成自然语言回答。");
                }
                String text = reply.toString();
                for (char c : text.toCharArray()) {
                    onDelta.accept(String.valueOf(c));
                    Thread.sleep(14);
                }
                conversation.append(sessionId, "assistant", text);
                onDone.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                onError.accept(e.getMessage());
            }
        });
    }

    private static String abbreviate(String s, int max) {
        String one = s.replace('\n', ' ');
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }

    private static int parseCount(String v) {
        try {
            return v == null ? 0 : Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public void cancel(String sessionId) {
        Disposable d = inflight.remove(sessionId);
        if (d != null && !d.isDisposed()) {
            d.dispose();
            log.info("取消上游大模型请求 sessionId={}", sessionId);
        }
    }
}
