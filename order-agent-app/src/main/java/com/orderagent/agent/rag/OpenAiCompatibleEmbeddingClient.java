package com.orderagent.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI-compatible embedding client (e.g. Aliyun Bailian / DashScope text-embedding-v4).
 */
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {

    public static final int DEFAULT_BATCH_SIZE = 10;

    private final RestClient restClient;
    private final URI embeddingsUri;
    private final String model;
    private final int dimension;
    private final int batchSize;

    public OpenAiCompatibleEmbeddingClient(String baseUrl, String apiKey, String model,
                                           int dimension, int batchSize, int timeoutMs) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("Embedding apiKey must not be blank");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Embedding model must not be blank");
        }
        if (dimension <= 0) {
            throw new IllegalArgumentException("Embedding dimension must be positive");
        }
        this.embeddingsUri = URI.create(resolveEmbeddingsUrl(baseUrl));
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        if (timeoutMs > 0) {
            requestFactory.setConnectTimeout(timeoutMs);
            requestFactory.setReadTimeout(timeoutMs);
        }
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim())
                .build();
        this.model = model.trim();
        this.dimension = dimension;
        this.batchSize = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
    }

    static String resolveEmbeddingsUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Embedding baseUrl must not be blank");
        }
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Embedding baseUrl must not be blank");
        }
        return normalized.endsWith("/v1")
                ? normalized + "/embeddings"
                : normalized + "/v1/embeddings";
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String provider() {
        return "openai:" + model;
    }

    @Override
    public List<float[]> embed(List<String> texts, Kind kind) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> result = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += batchSize) {
            int end = Math.min(texts.size(), start + batchSize);
            result.addAll(embedBatch(texts.subList(start, end)));
        }
        return result;
    }

    private List<float[]> embedBatch(List<String> batch) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("input", batch);
        request.put("dimensions", dimension);
        request.put("encoding_format", "float");

        JsonNode response;
        try {
            response = restClient.post()
                    .uri(embeddingsUri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException error) {
            throw new IllegalStateException(
                    "Embedding API request failed for " + provider() + ": " + error.getMessage(), error);
        }

        if (response == null) {
            throw new IllegalStateException("Empty embedding response from " + provider());
        }
        if (response.hasNonNull("error")) {
            throw new IllegalStateException("Embedding API error from " + provider() + ": " + response.path("error"));
        }

        JsonNode dataNode = response.path("data");
        if (!dataNode.isArray() || dataNode.size() != batch.size()) {
            throw new IllegalStateException("Embedding API returned " + dataNode.size()
                    + " items for " + batch.size() + " texts");
        }

        float[][] ordered = new float[batch.size()][];
        for (JsonNode item : dataNode) {
            JsonNode indexNode = item.get("index");
            if (indexNode == null || !indexNode.isIntegralNumber()) {
                throw new IllegalStateException("Embedding response item missing integer index");
            }
            int idx = indexNode.asInt();
            if (idx < 0 || idx >= batch.size()) {
                throw new IllegalStateException("Embedding response index out of range: " + idx);
            }
            if (ordered[idx] != null) {
                throw new IllegalStateException("Duplicate embedding index: " + idx);
            }

            JsonNode vectorNode = item.path("embedding");
            if (!vectorNode.isArray() || vectorNode.size() != dimension) {
                throw new IllegalStateException("Unexpected embedding dimension " + vectorNode.size()
                        + ", expected " + dimension);
            }
            float[] vector = new float[dimension];
            for (int i = 0; i < dimension; i++) {
                JsonNode element = vectorNode.get(i);
                if (element == null || !element.isNumber()) {
                    throw new IllegalStateException("Non-numeric embedding value at position " + i);
                }
                vector[i] = (float) element.asDouble();
            }
            ordered[idx] = vector;
        }
        return Arrays.asList(ordered);
    }
}
