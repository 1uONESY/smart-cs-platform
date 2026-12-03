package com.luonesy.cs.config;

import io.netty.channel.ChannelOption;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

@Configuration
public class LlmConfig {

    @Bean
    public WebClient llmWebClient(LlmProperties props) {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                .responseTimeout(Duration.ofSeconds(props.timeoutSeconds()));

        return WebClient.builder()
                .baseUrl(props.baseUrl())
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                // 流式数据是边读边解析的，但单帧异常大时仍需上限，避免 OOM
                .codecs(c -> c.defaultCodecs().maxInMemorySize((int) props.maxInMemorySize().toBytes()))
                .build();
    }
}
