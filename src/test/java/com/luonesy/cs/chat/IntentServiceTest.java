package com.luonesy.cs.chat;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntentServiceTest {

    private final IntentService service = new IntentService();

    @Test
    void refundProgressWithoutOrderNoAsksForIt() {
        IntentService.Result r = service.detect("我的退款到哪了", Map.of());
        assertEquals(IntentService.Intent.REFUND_PROGRESS, r.intent());
        assertEquals("orderNo", r.missingSlot());
        assertTrue(r.needAsk());
    }

    @Test
    void refundProgressWithOrderNoSkipsAsk() {
        IntentService.Result r = service.detect("订单1234567890123退款到哪了", Map.of());
        assertEquals(IntentService.Intent.REFUND_PROGRESS, r.intent());
        assertFalse(r.needAsk());
        assertEquals("1234567890123", r.slots().get("orderNo"));
    }

    @Test
    void awaitingOrderNoPicksUpPreviousIntent() {
        Map<String, String> state = Map.of("intent", "REFUND_PROGRESS", "stage", "AWAIT_ORDERNO");
        IntentService.Result r = service.detect("1234567890123", state);
        assertEquals(IntentService.Intent.REFUND_PROGRESS, r.intent());
        assertFalse(r.needAsk());
    }

    @Test
    void humanTransferIntent() {
        assertEquals(IntentService.Intent.HUMAN, service.detect("我要转人工", Map.of()).intent());
        assertEquals(IntentService.Intent.HUMAN, service.detect("找人工客服", Map.of()).intent());
    }

    @Test
    void orderStatusWithoutOrderNoAsksForIt() {
        IntentService.Result r = service.detect("查一下订单物流", Map.of());
        assertEquals(IntentService.Intent.ORDER_STATUS, r.intent());
        assertEquals("orderNo", r.missingSlot());
    }

    @Test
    void refundPolicyNeedsNoOrderNo() {
        IntentService.Result r = service.detect("退款政策是什么", Map.of());
        assertEquals(IntentService.Intent.REFUND_POLICY, r.intent());
        assertFalse(r.needAsk());
        assertNull(r.missingSlot());
    }

    @Test
    void generalChat() {
        assertEquals(IntentService.Intent.GENERAL, service.detect("你好", Map.of()).intent());
    }
}
