package com.luonesy.cs.chat;

import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量状态机：识别意图 → 检查槽位 → 缺失就反问。
 *
 * 这套规则只负责「确定性高、必须查数据」的意图（退款进度、订单状态、转人工），
 * 其余开放问题交给大模型 + RAG。生产上意图识别可以换小模型，但状态机流程是一样的。
 */
@Service
public class IntentService {

    public enum Intent {
        REFUND_PROGRESS, ORDER_STATUS, HUMAN, REFUND_POLICY, GENERAL
    }

    /** 意图 + 缺失槽位（null 表示齐了）+ 反问话术 + 已抽到的槽位 */
    public record Result(Intent intent, String missingSlot, String askText, Map<String, String> slots) {
        public boolean needAsk() {
            return missingSlot != null;
        }
    }

    /** 订单号一般是纯数字，长度 8~20；允许用户带「订单号是 xxx」这种说法 */
    private static final Pattern ORDER_NO = Pattern.compile("(\\d{8,20})");

    public Result detect(String text, Map<String, String> state) {
        String orderNo = extractOrderNo(text);
        Map<String, String> slots = new HashMap<>();
        if (orderNo != null) {
            slots.put("orderNo", orderNo);
        }

        String prevStage = state == null ? "" : state.getOrDefault("stage", "");
        String prevIntent = state == null ? "" : state.getOrDefault("intent", "");

        // 上一轮在等订单号，这一轮用户把号码发过来了 → 槽位补齐，继续原意图
        if ("AWAIT_ORDERNO".equals(prevStage) && orderNo != null && !prevIntent.isEmpty()) {
            return new Result(Intent.valueOf(prevIntent), null, null, slots);
        }

        if (text.contains("转人工") || text.contains("人工客服") || text.contains("真人")) {
            return new Result(Intent.HUMAN, null, null, slots);
        }

        boolean refund = text.contains("退款") || text.contains("退货") || text.contains("退钱");
        boolean progress = text.contains("到哪") || text.contains("进度") || text.contains("多久到")
                || text.contains("什么时候到") || text.contains("到账");
        boolean orderQuery = text.contains("订单") && (text.contains("状态") || text.contains("物流") || text.contains("到哪") || text.contains("查"));

        if (refund && progress) {
            if (orderNo == null) {
                return new Result(Intent.REFUND_PROGRESS, "orderNo",
                        "好的，我帮你查退款进度～麻烦把订单号发我一下（在「我的订单」里可以复制）。", slots);
            }
            return new Result(Intent.REFUND_PROGRESS, null, null, slots);
        }

        if (orderQuery) {
            if (orderNo == null) {
                return new Result(Intent.ORDER_STATUS, "orderNo",
                        "可以，把订单号发我一下，我马上帮你查物流状态。", slots);
            }
            return new Result(Intent.ORDER_STATUS, null, null, slots);
        }

        if (refund) {
            return new Result(Intent.REFUND_POLICY, null, null, slots);
        }

        return new Result(Intent.GENERAL, null, null, slots);
    }

    private String extractOrderNo(String text) {
        Matcher m = ORDER_NO.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
