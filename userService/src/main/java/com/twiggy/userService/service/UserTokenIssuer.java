package com.twiggy.userService.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserTokenIssuer {

    public static final String ISSUER = "twiggy-user";
    public static final String COMMERCE_AUDIENCE = "twiggy-commerce";
    public static final String MCP_AUDIENCE = "twiggy-mcp";

    private final JwtEncoder encoder;

    public String issueMcpToken(UUID userId) {
        return issueToken(userId, List.of(MCP_AUDIENCE));
    }

    public String issueLoginToken(UUID userId) {
        return issueToken(userId, List.of(COMMERCE_AUDIENCE, MCP_AUDIENCE));
    }

    private String issueToken(UUID userId, List<String> audiences) {
        Instant now = Instant.now();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(audiences)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofHours(1)))
                .id(UUID.randomUUID().toString())
                .build();

        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
