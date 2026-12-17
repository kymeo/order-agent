package com.orderagent.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MiniMax embo-01 embedding client (POST /v1/embeddings with {model, type: db|query, texts}).
 */
public class MiniMaxEmbeddingClient implements EmbeddingClient {

    private final RestClient restClient;
    private final String model;
    private final int dimension;

    public MiniMaxEmbeddingClient(String baseUrl, String apiKey, String model, int dimension, int timeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeoutMs);
        requestFactory.setReadTimeout(timeoutMs);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .build();
        this.model = model;
        this.dimension = dimension;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String provider() {
        return "minimax:" + model;
    }

    @Override
    public List<float[]> embed(List<String> texts, Kind kind) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("type", kind == Kind.DB ? "db" : "query");
        request.put("texts", texts);
        JsonNode response = restClient.post()
                .uri("/v1/embeddings")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("Empty embedding response from " + provider());
        }
        JsonNode baseResp = response.path("base_resp");
        int statusCode = baseResp.path("status_code").asInt(-1);
        if (statusCode != 0) {
            throw new IllegalStateException("Embedding API error " + statusCode + ": "
                    + baseResp.path("status_msg").asText("unknown"));
        }
        JsonNode vectorsNode = response.path("vectors");
        if (!vectorsNode.isArray() || vectorsNode.size() != texts.size()) {
            throw new IllegalStateException("Embedding API returned " + vectorsNode.size()
                    + " vectors for " + texts.size() + " texts");
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (JsonNode vectorNode : vectorsNode) {
            if (!vectorNode.isArray() || vectorNode.size() != dimension) {
                throw new IllegalStateException("Unexpected embedding dimension " + vectorNode.size());
            }
            float[] vector = new float[dimension];
            for (int i = 0; i < dimension; i++) {
                vector[i] = (float) vectorNode.get(i).asDouble();
            }
            vectors.add(vector);
        }
        return vectors;
    }
}
