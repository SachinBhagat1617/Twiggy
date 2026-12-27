package com.twiggy.catalogueService.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;

import com.twiggy.catalogueService.controller.CatalogueQuoteController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class CatalogueAccessConfiguration implements WebMvcConfigurer, HandlerInterceptor {
    private static final String GATEWAY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String ORDERING_HEADER = "X-Twiggy-Ordering-Key";

    private final byte[] gatewayKey;
    private final byte[] orderingKey;
    private final JsonMapper mapper;

    CatalogueAccessConfiguration(@Value("${twiggy.catalogue.gateway-key}") String gatewayKey,
                                 @Value("${twiggy.catalogue.ordering-key}") String orderingKey,
                                 JsonMapper mapper) {
        this.gatewayKey = validatedKey(gatewayKey, "TWIGGY_CATALOGUE_GATEWAY_KEY");
        this.orderingKey = validatedKey(orderingKey, "TWIGGY_ORDERING_UPSTREAM_KEY");
        if (MessageDigest.isEqual(this.gatewayKey, this.orderingKey)) {
            throw new IllegalArgumentException("Catalogue gateway and ordering keys must be different");
        }
        this.mapper = mapper;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        // Authorize the handler MVC selected even when the URI uses alternate encoding or matrix parameters.
        boolean quote = handler instanceof HandlerMethod method && method.getBeanType() == CatalogueQuoteController.class;
        String header = quote ? ORDERING_HEADER : GATEWAY_HEADER;
        byte[] expectedKey = quote ? orderingKey : gatewayKey;
        if (matchesKey(request, header, expectedKey)) {
            return true;
        }

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), Map.of(
                "code", quote ? "ORDERING_REQUIRED" : "GATEWAY_REQUIRED",
                "message", quote ? "Catalogue quotes require an ordering request"
                                 : "Catalogue access requires a gateway request"));
        return false;
    }

    private static boolean matchesKey(HttpServletRequest request, String header, byte[] expectedKey) {
        var values = request.getHeaders(header);
        if (!values.hasMoreElements()) {
            return false;
        }
        String value = values.nextElement();
        return !values.hasMoreElements() && MessageDigest.isEqual(expectedKey, value.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] validatedKey(String configuredKey, String variable) {
        String message = variable + " must be the canonical Base64 form of 32 bytes";
        try {
            byte[] decoded = Base64.getDecoder().decode(configuredKey);
            if (decoded.length == 32 && Base64.getEncoder().encodeToString(decoded).equals(configuredKey)) {
                return configuredKey.getBytes(StandardCharsets.US_ASCII);
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(message, exception);
        }
        throw new IllegalArgumentException(message);
    }
}
