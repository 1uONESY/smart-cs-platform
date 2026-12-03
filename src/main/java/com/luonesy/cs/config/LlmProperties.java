package com.luonesy.cs.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSeconds,
        DataSize maxInMemorySize
) {
    /** 没配 key 时自动降级为内置 Mock 流式，保证功能可演示 */
    public boolean enabled() {
        return apiKey != null && !apiKey.isBlank();
    }
}
