package com.twiggy.orderingService.integration;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
public class OrderingUpstreamConfiguration {

    @Bean("orderingUpstreamClientBuilder")
    @Profile("!cloud")
    RestClient.Builder directClientBuilder() {
        return newClientBuilder();
    }

    @Bean("orderingUpstreamClientBuilder")
    @Profile("cloud")
    @LoadBalanced
    RestClient.Builder discoveryClientBuilder() {
        return newClientBuilder();
    }

    private static RestClient.Builder newClientBuilder() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(4));
        return RestClient.builder().requestFactory(requests);
    }
}
