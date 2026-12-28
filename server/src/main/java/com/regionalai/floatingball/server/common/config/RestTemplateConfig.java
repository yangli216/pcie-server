package com.regionalai.floatingball.server.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.apache.http.impl.client.HttpClients;
import com.regionalai.floatingball.server.common.outbound.CancellableStreamingRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

@Configuration
public class RestTemplateConfig {

    @Bean
    @Primary
    public RestTemplate restTemplate(@Value("${floating-ball.ai.connect-timeout-ms}") int connectTimeoutMs,
                                     @Value("${floating-ball.ai.read-timeout-ms}") int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }

    @Bean(destroyMethod = "destroy")
    public CancellableStreamingRequestFactory aiStreamingRequestFactory(@Value("${floating-ball.ai.connect-timeout-ms}") int connectTimeoutMs,
                                                                        @Value("${floating-ball.ai.read-timeout-ms}") int readTimeoutMs) {
        CancellableStreamingRequestFactory factory = new CancellableStreamingRequestFactory(HttpClients.custom()
            .disableAutomaticRetries().disableRedirectHandling().setMaxConnTotal(16).setMaxConnPerRoute(16).build());
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setConnectionRequestTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }

    @Bean(name = "aiStreamingRestTemplate")
    public RestTemplate aiStreamingRestTemplate(@Qualifier("aiStreamingRequestFactory") CancellableStreamingRequestFactory factory) {
        return new RestTemplate(factory);
    }
}
