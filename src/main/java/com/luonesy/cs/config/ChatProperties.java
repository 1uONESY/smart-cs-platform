package com.luonesy.cs.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "chat")
public record ChatProperties(
        int historyMaxTurns,
        int sessionTtlMinutes,
        int heartbeatSeconds,
        int idleTimeoutSeconds
) {
}
