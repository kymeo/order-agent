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
    private static final MediaType JS_UTF8 = new MediaType("text", "javascript", StandardCharsets.UTF_8);
    private static final MediaType CSS_UTF8 = new MediaType("text", "css", StandardCharsets.UTF_8);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        MediaType targetType = targetMediaType(path);
        if (targetType != null) {
            exchange.getResponse().beforeCommit(() -> {
                if (exchange.getResponse().getStatusCode() == null
                        || exchange.getResponse().getStatusCode().is2xxSuccessful()) {
                    exchange.getResponse().getHeaders().setContentType(targetType);
                }
                return Mono.empty();
            });
        }
        return chain.filter(exchange);
    }

    private MediaType targetMediaType(String path) {
        if ("/".equals(path) || path.endsWith(".html")) {
            return HTML_UTF8;
        }
        if (path.endsWith(".js") || path.endsWith(".mjs")) {
            return JS_UTF8;
        }
        if (path.endsWith(".css")) {
            return CSS_UTF8;
        }
        return null;
    }
}
