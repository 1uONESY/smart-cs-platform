package com.luonesy.cs.transfer;

/**
 * 转人工请求事件：对话服务只负责"判断该转了"，具体怎么排队、通知谁交给 WS 层。
 */
public record TransferRequestEvent(String sessionId, long userId, String reason) {
}
