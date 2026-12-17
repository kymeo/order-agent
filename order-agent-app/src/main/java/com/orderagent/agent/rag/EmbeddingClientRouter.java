package com.orderagent.agent.rag;

import com.orderagent.agent.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Chooses the embedding provider: explicit minimax/hash, or auto (MiniMax when LLM_API_KEY exists, local hash fallback).
 */
@Component
public class EmbeddingClientRouter implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClientRouter.class);

    private final HashingEmbeddingClient hashingClient;
    private final MiniMaxEmbeddingClient miniMaxClient;
    private final boolean autoFallback;
    private final int dimension;
    private volatile EmbeddingClient active;

    public EmbeddingClientRouter(RagProperties properties) {
        RagProperties.Embedding embedding = properties.getEmbedding();
        String provider = embedding.getProvider() == null ? "auto" : embedding.getProvider().trim().toLowerCase(Locale.ROOT);
        this.dimension = embedding.getDimension();
        this.hashingClient = new HashingEmbeddingClient(dimension);
        boolean hasKey = embedding.getApiKey() != null && !embedding.getApiKey().isBlank();
        if ("hash".equals(provider)) {
            this.miniMaxClient = null;
            this.autoFallback = false;
            this.active = hashingClient;
        } else if ("minimax".equals(provider)) {
            this.miniMaxClient = hasKey
                    ? new MiniMaxEmbeddingClient(embedding.getBaseUrl(), embedding.getApiKey(), embedding.getModel(),
                    dimension, embedding.getTimeoutMs())
                    : null;
            this.autoFallback = false;
            if (hasKey) {
                this.active = miniMaxClient;
            } else {
                log.warn("Embedding provider=minimax but LLM_API_KEY is missing; using local hash embeddings");
                this.active = hashingClient;
            }
        } else {
            this.miniMaxClient = hasKey
                    ? new MiniMaxEmbeddingClient(embedding.getBaseUrl(), embedding.getApiKey(), embedding.getModel(),
                    dimension, embedding.getTimeoutMs())
                    : null;
            this.autoFallback = true;
            this.active = hasKey ? miniMaxClient : hashingClient;
        }
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String provider() {
        return active.provider();
    }

    @Override
    public List<float[]> embed(List<String> texts, Kind kind) {
        EmbeddingClient delegate = active;
        if (delegate == hashingClient) {
            return hashingClient.embed(texts, kind);
        }
        try {
            return delegate.embed(texts, kind);
        } catch (RuntimeException error) {
            if (!autoFallback) {
                throw error;
            }
            log.warn("Embedding provider {} failed ({}); switching to local hash embeddings",
                    delegate.provider(), error.getMessage());
            synchronized (this) {
                if (active == delegate) {
                    active = hashingClient;
                }
            }
            return hashingClient.embed(texts, kind);
        }
    }
}
