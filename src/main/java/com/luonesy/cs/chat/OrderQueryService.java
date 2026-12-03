package com.luonesy.cs.chat;

import org.springframework.stereotype.Service;

/**
 * 订单 / 退款查询的桩实现。
 * 生产上应接订单中心 RPC，这里用固定话术模拟，保证多轮对话链路可完整演示。
 */
@Service
public class OrderQueryService {

    public String refundProgress(String orderNo) {
        return "订单 " + orderNo + " 的退款进度如下：\n"
                + "· 12-02 14:20 退款申请已审核通过\n"
                + "· 12-02 14:25 已发起原路退回\n"
                + "· 预计 1~3 个工作日到账，请留意微信/支付宝账单\n\n"
                + "如果超过 3 个工作日仍未到账，可以回复「转人工」，我让坐席帮你查资金流水。";
    }

    public String orderStatus(String orderNo) {
        return "订单 " + orderNo + " 当前状态：已签收\n"
                + "· 11-30 10:12 已从华东仓发出\n"
                + "· 12-01 16:20 本人签收（顺丰速运）\n\n"
                + "如果实际没收到，可能是放到了代收点，建议先看下驿站短信；确实丢件的话回复「转人工」，我帮你发起理赔。";
    }
}
