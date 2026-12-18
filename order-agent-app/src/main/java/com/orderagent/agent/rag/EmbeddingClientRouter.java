package com.orderagent.agent.rag;

import com.orderagent.agent.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Chooses the embedding provider: explicit openai/minimax/hash, or auto (MiniMax for embo-* or minimax URLs,
 * OpenAI-compatible otherwise when API key exists, with local hash fallback).
 */
@Component
public class EmbeddingClientRouter implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClientRouter.class);

    private final HashingEmbeddingClient hashingClient;
    private final boolean autoFallback;
    private final int dimension;
    private volatile EmbeddingClient active;

    public EmbeddingClientRouter(RagProperties properties) {
        RagProperties.Embedding embedding = properties.getEmbedding();
        String configured = embedding.getProvider() == null ? "auto"
                : embedding.getProvider().trim().toLowerCase(Locale.ROOT);
        this.dimension = embedding.getDimension();
        this.hashingClient = new HashingEmbeddingClient(dimension);
        boolean hasKey = embedding.getApiKey() != null && !embedding.getApiKey().isBlank();

        if ("hash".equals(configured)) {
            this.autoFallback = false;
            this.active = hashingClient;
        } else if ("openai".equals(configured)) {
            if (!hasKey) {
                throw new IllegalStateException(
                        "Embedding provider=openai requires RAG_EMBEDDING_API_KEY or LLM_API_KEY");
            }
            this.autoFallback = false;
            this.active = createOpenAiClient(embedding);
        } else if ("minimax".equals(configured)) {
            this.autoFallback = false;
            if (hasKey) {
                this.active = createMiniMaxClient(embedding);
            } else {
                log.warn("Embedding provider=minimax but LLM_API_KEY is missing; using local hash embeddings");
                this.active = hashingClient;
            }
        } else if ("auto".equals(configured) || configured.isEmpty()) {
            this.autoFallback = true;
            if (!hasKey) {
                this.active = hashingClient;
            } else if (isMiniMaxConfig(embedding.getModel(), embedding.getBaseUrl())) {
                this.active = createMiniMaxClient(embedding);
            } else {
                this.active = createOpenAiClient(embedding);
            }
        } else {
            throw new IllegalArgumentException("Unsupported embedding provider: " + configured);
        }
    }

    static boolean isMiniMaxConfig(String model, String baseUrl) {
        String normalizedModel = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);
        String normalizedBaseUrl = baseUrl == null ? "" : baseUrl.trim().toLowerCase(Locale.ROOT);
        return normalizedModel.startsWith("embo-") || normalizedBaseUrl.contains("minimax");
    }

    private OpenAiCompatibleEmbeddingClient createOpenAiClient(RagProperties.Embedding embedding) {
        return new OpenAiCompatibleEmbeddingClient(
                embedding.getBaseUrl(),
                embedding.getApiKey(),
                embedding.getModel(),
                dimension,
                embedding.getBatchSize(),
                embedding.getTimeoutMs());
    }

    private MiniMaxEmbeddingClient createMiniMaxClient(RagProperties.Embedding embedding) {
        return new MiniMaxEmbeddingClient(
                embedding.getBaseUrl(),
                embedding.getApiKey(),
                embedding.getModel(),
                dimension,
                embedding.getTimeoutMs());
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String provider() {
        return active.provider();
    }

    public boolean isRealEmbedding() {
        return active != hashingClient;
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
