package com.orderagent.agent.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * Serves the static demo console with an explicit UTF-8 charset so browsers and HTTP clients decode
 * the Chinese copy correctly.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class StaticCharsetWebFilter implements WebFilter {

    private static final MediaType HTML_UTF8 = new MediaType("text", "html", StandardCharsets.UTF_8);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if ("/".equals(path) || path.endsWith(".html")) {
            exchange.getResponse().beforeCommit(() -> {
                exchange.getResponse().getHeaders().setContentType(HTML_UTF8);
                return Mono.empty();
            });
        }
        return chain.filter(exchange);
    }
}
