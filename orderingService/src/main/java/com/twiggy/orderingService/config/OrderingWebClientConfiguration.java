package com.twiggy.orderingService.config;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration(proxyBeanMethods = false)
public class OrderingWebClientConfiguration {

    @Bean("orderingWebClientBuilder")
    @Profile("!cloud")
    WebClient.Builder directClientBuilder() {
        return newClientBuilder();
    }

    @Bean("orderingWebClientBuilder")
    @Profile("cloud")
    @LoadBalanced
    WebClient.Builder discoveryClientBuilder() {
        return newClientBuilder();
    }

    private static WebClient.Builder newClientBuilder() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return WebClient.builder().clientConnector(new JdkClientHttpConnector(client));
    }
}
