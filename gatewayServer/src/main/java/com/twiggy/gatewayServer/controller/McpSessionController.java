package com.twiggy.gatewayServer.controller;

import java.util.UUID;

import com.twiggy.gatewayServer.dto.McpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class McpSessionController {
    @GetMapping("/api/mcp/session")
    public ResponseEntity<McpSession> session(AbstractOAuth2TokenAuthenticationToken<?> authentication) {
        var session = new McpSession(UUID.fromString(authentication.getName()), authentication.getToken().getExpiresAt());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session);
    }
}
