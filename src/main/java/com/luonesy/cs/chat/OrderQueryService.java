package com.luonesy.cs.chat;

import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 订单 / 退款查询：查 demo_order 表（结构化数据），查不到明确提示。
 * 生产上应接订单中心 RPC，这里用演示表模拟，保证多轮对话链路可完整演示。
 */
@Service
public class OrderQueryService {

    private final OrderRepository orderRepository;

    public OrderQueryService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public String refundProgress(String orderNo) {
        Map<String, Object> o = orderRepository.findByOrderNo(orderNo);
        if (o == null) {
            return "没有查到订单 " + orderNo + "，请确认订单号是否正确（在「我的订单」里可复制）。";
        }
        Object refundObj = o.get("refund_status");
        String refund = refundObj == null ? "NONE" : String.valueOf(refundObj);
        return switch (refund) {
            case "REVIEWING" -> "订单 " + orderNo + " 的退款申请正在审核中，预计 1 个工作日内完成审核，请留意短信通知。";
            case "REFUNDING" -> "订单 " + orderNo + " 的退款已审核通过，正在原路退回，预计 1~3 个工作日到账。\n"
                    + "如果超过 3 个工作日仍未到账，可以回复「转人工」，我让坐席帮你查资金流水。";
            case "REFUNDED" -> "订单 " + orderNo + " 的退款已到账，请留意原支付渠道的到账记录。";
            default -> "订单 " + orderNo + " 当前没有退款记录。如需申请退款，可以回复「转人工」帮您处理。";
        };
    }

    public String orderStatus(String orderNo) {
        Map<String, Object> o = orderRepository.findByOrderNo(orderNo);
        if (o == null) {
            return "没有查到订单 " + orderNo + "，请确认订单号是否正确（在「我的订单」里可复制）。";
        }
        String status = String.valueOf(o.get("status"));
        return switch (status) {
            case "PAID" -> "订单 " + orderNo + " 已支付，正在等待仓库发货。";
            case "SHIPPED" -> "订单 " + orderNo + " 已从仓库发出，正在运输途中，请留意物流更新。";
            case "SIGNED" -> "订单 " + orderNo + " 当前状态：已签收。如果实际没收到，可能是放到了代收点，建议先看下驿站短信；确实丢件的话回复「转人工」，我帮你发起理赔。";
            default -> "订单 " + orderNo + " 当前状态：" + status + "。";
        };
    }
}
