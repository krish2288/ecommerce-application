package com.ecommerce.gateway.security;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Extracts Bearer tokens from incoming {@link HttpHeaders#AUTHORIZATION} headers without blocking.
 */
@Component
public class BearerTokenServerAuthenticationConverter implements ServerAuthenticationConverter {

    private static final String BEARER_PREFIX = "Bearer ";

    @Override
    public Mono<Authentication> convert(ServerWebExchange exchange) {
        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null) {
            return Mono.empty();
        }
        if (!authHeader.startsWith(BEARER_PREFIX)) {
            return Mono.just(new UsernamePasswordAuthenticationToken("", ""));
        }
        String token = authHeader.substring(BEARER_PREFIX.length()).trim();
        return Mono.just(new UsernamePasswordAuthenticationToken(token, token));
    }
}

