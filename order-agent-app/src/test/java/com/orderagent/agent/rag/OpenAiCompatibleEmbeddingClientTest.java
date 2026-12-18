package com.orderagent.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.agent.config.RagProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiCompatibleEmbeddingClientTest {

    private static final int DIM = 1536;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    void normalizesBaseUrlWithAndWithoutV1Suffix() {
        assertThat(OpenAiCompatibleEmbeddingClient.resolveEmbeddingsUrl(
                "https://dashscope.aliyuncs.com/compatible-mode"))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertThat(OpenAiCompatibleEmbeddingClient.resolveEmbeddingsUrl(
                "https://dashscope.aliyuncs.com/compatible-mode/"))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertThat(OpenAiCompatibleEmbeddingClient.resolveEmbeddingsUrl(
                "https://dashscope.aliyuncs.com/compatible-mode/v1"))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertThat(OpenAiCompatibleEmbeddingClient.resolveEmbeddingsUrl(
                "https://dashscope.aliyuncs.com/compatible-mode/v1/"))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertThat(OpenAiCompatibleEmbeddingClient.resolveEmbeddingsUrl("https://api.openai.com///"))
                .isEqualTo("https://api.openai.com/v1/embeddings");
    }

    @Test
    void hitsV1EmbeddingsForBaseUrlWithoutAndWithV1AndSendsExpectedJsonAndAuth() throws Exception {
        List<CapturedRequest> captured = new CopyOnWriteArrayList<>();
        String basePrefix = startServer("/compatible-mode/v1/embeddings", exchange -> {
            CapturedRequest req = capture(exchange);
            captured.add(req);
            List<String> inputs = readInputs(req.body());
            sendJson(exchange, 200, buildResponse(inputs, DIM, 0, false));
        });

        OpenAiCompatibleEmbeddingClient withoutV1 = new OpenAiCompatibleEmbeddingClient(
                basePrefix + "/compatible-mode", "sk-dashscope-test", "text-embedding-v4", DIM, 10, 5000);
        List<float[]> firstVectors = withoutV1.embed(List.of("退货政策", "拆封化妆品"), EmbeddingClient.Kind.QUERY);

        OpenAiCompatibleEmbeddingClient withV1 = new OpenAiCompatibleEmbeddingClient(
                basePrefix + "/compatible-mode/v1/", "sk-dashscope-test", "text-embedding-v4", DIM, 10, 5000);
        List<float[]> secondVectors = withV1.embed(List.of("运费险规则"), EmbeddingClient.Kind.DB);

        assertThat(withoutV1.dimension()).isEqualTo(DIM);
        assertThat(withoutV1.provider()).isEqualTo("openai:text-embedding-v4");
        assertThat(firstVectors).hasSize(2);
        assertThat(firstVectors.get(0)).hasSize(DIM);
        assertThat(firstVectors.get(0)[0]).isEqualTo(0.0f);
        assertThat(firstVectors.get(1)[0]).isEqualTo(1.0f);
        assertThat(secondVectors).hasSize(1);
        assertThat(secondVectors.get(0)).hasSize(DIM);

        assertThat(captured).hasSize(2);
        for (CapturedRequest req : captured) {
            assertThat(req.path()).isEqualTo("/compatible-mode/v1/embeddings");
            assertThat(req.authorization()).isEqualTo("Bearer sk-dashscope-test");
            assertThat(req.body().path("model").asText()).isEqualTo("text-embedding-v4");
            assertThat(req.body().path("dimensions").asInt()).isEqualTo(DIM);
            assertThat(req.body().path("encoding_format").asText()).isEqualTo("float");
        }
        assertThat(readInputs(captured.get(0).body())).containsExactly("退货政策", "拆封化妆品");
        assertThat(readInputs(captured.get(1).body())).containsExactly("运费险规则");
    }

    @Test
    void chunks23ItemsInto10Plus10Plus3BatchesAndSortsOutOfOrderResponseIndices() throws Exception {
        List<Integer> batchSizes = new CopyOnWriteArrayList<>();
        AtomicInteger offset = new AtomicInteger(0);
        String basePrefix = startServer("/v1/embeddings", exchange -> {
            CapturedRequest req = capture(exchange);
            List<String> inputs = readInputs(req.body());
            batchSizes.add(inputs.size());
            int batchStart = offset.getAndAdd(inputs.size());
            sendJson(exchange, 200, buildResponse(inputs, DIM, batchStart, true));
        });

        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            texts.add("clause-" + i);
        }

        OpenAiCompatibleEmbeddingClient client = new OpenAiCompatibleEmbeddingClient(
                basePrefix, "sk-batch-key", "text-embedding-v4", DIM, 10, 5000);
        List<float[]> vectors = client.embed(texts, EmbeddingClient.Kind.DB);

        assertThat(batchSizes).containsExactly(10, 10, 3);
        assertThat(vectors).hasSize(23);
        for (int i = 0; i < 23; i++) {
            assertThat(vectors.get(i)).hasSize(DIM);
            assertThat(vectors.get(i)[0]).isEqualTo((float) i);
            assertThat(vectors.get(i)[DIM - 1]).isEqualTo((float) (i + 100));
        }
    }

    @Test
    void validatesDimensionHttpErrorsAndSchemaWithoutFakingVectors() throws Exception {
        String wrongDimBase = startServer("/v1/embeddings", exchange -> {
            CapturedRequest req = capture(exchange);
            List<String> inputs = readInputs(req.body());
            sendJson(exchange, 200, buildResponse(inputs, 1024, 0, false));
        });
        OpenAiCompatibleEmbeddingClient wrongDimClient = new OpenAiCompatibleEmbeddingClient(
                wrongDimBase, "sk-key", "text-embedding-v4", DIM, 10, 5000);
        assertThatThrownBy(() -> wrongDimClient.embed(List.of("hello"), EmbeddingClient.Kind.QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("1024");
        assertThat(wrongDimClient.embed(List.of(), EmbeddingClient.Kind.QUERY)).isEmpty();
        stopServer();

        String errorBase = startServer("/v1/embeddings", exchange -> {
            capture(exchange);
            sendJson(exchange, 401, Map.of("error", Map.of("message", "Invalid API key")));
        });
        OpenAiCompatibleEmbeddingClient errorClient = new OpenAiCompatibleEmbeddingClient(
                errorBase, "sk-bad", "text-embedding-v4", DIM, 10, 5000);
        assertThatThrownBy(() -> errorClient.embed(List.of("hello"), EmbeddingClient.Kind.QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("401");
        stopServer();

        String badIndexBase = startServer("/v1/embeddings", exchange -> {
            capture(exchange);
            Map<String, Object> dup = Map.of("data", List.of(
                    Map.of("index", 0, "embedding", constantVector(DIM, 1.0)),
                    Map.of("index", 0, "embedding", constantVector(DIM, 2.0))));
            sendJson(exchange, 200, dup);
        });
        OpenAiCompatibleEmbeddingClient badIndexClient = new OpenAiCompatibleEmbeddingClient(
                badIndexBase, "sk-key", "text-embedding-v4", DIM, 10, 5000);
        assertThatThrownBy(() -> badIndexClient.embed(List.of("a", "b"), EmbeddingClient.Kind.QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate");
    }

    @Test
    void routerSelectsOpenAiMinimaxAndHashCleanly() throws Exception {
        List<String> paths = new CopyOnWriteArrayList<>();
        String localBase = startServer("/compatible-mode/v1/embeddings", exchange -> {
            CapturedRequest req = capture(exchange);
            paths.add(req.path());
            sendJson(exchange, 200, buildResponse(readInputs(req.body()), DIM, 0, false));
        });

        // Explicit provider=openai with key -> OpenAiCompatibleEmbeddingClient
        RagProperties explicitOpenAi = props("openai", "text-embedding-v4",
                localBase + "/compatible-mode", "sk-key", 10);
        EmbeddingClientRouter openAiRouter = new EmbeddingClientRouter(explicitOpenAi);
        assertThat(openAiRouter.provider()).isEqualTo("openai:text-embedding-v4");
        assertThat(openAiRouter.isRealEmbedding()).isTrue();
        assertThat(openAiRouter.embed(List.of("测试"), EmbeddingClient.Kind.QUERY)).hasSize(1);
        assertThat(paths).containsExactly("/compatible-mode/v1/embeddings");

        // Explicit provider=openai with HTTP error -> propagates error, never silently falls back to hash
        stopServer();
        String failingBase = startServer("/compatible-mode/v1/embeddings", exchange -> {
            capture(exchange);
            sendJson(exchange, 500, Map.of("error", Map.of("message", "upstream failed")));
        });
        EmbeddingClientRouter failingOpenAiRouter = new EmbeddingClientRouter(
                props("openai", "text-embedding-v4", failingBase + "/compatible-mode", "sk-key", 10));
        assertThatThrownBy(() -> failingOpenAiRouter.embed(List.of("测试"), EmbeddingClient.Kind.QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500");
        assertThat(failingOpenAiRouter.provider()).isEqualTo("openai:text-embedding-v4");

        // Explicit provider=openai without key -> throws, never silently fakes
        RagProperties missingKeyOpenAi = props("openai", "text-embedding-v4",
                "https://dashscope.aliyuncs.com/compatible-mode", "   ", 10);
        assertThatThrownBy(() -> new EmbeddingClientRouter(missingKeyOpenAi))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("openai");

        // provider=auto + DashScope URL + text-embedding-v4 + key -> openai
        RagProperties autoDashScope = props("auto", "text-embedding-v4",
                "https://dashscope.aliyuncs.com/compatible-mode", "sk-dashscope", 10);
        EmbeddingClientRouter autoDashScopeRouter = new EmbeddingClientRouter(autoDashScope);
        assertThat(autoDashScopeRouter.provider()).isEqualTo("openai:text-embedding-v4");
        assertThat(autoDashScopeRouter.isRealEmbedding()).isTrue();

        // provider=auto + failing remote OpenAI endpoint -> falls back to hash
        EmbeddingClientRouter autoFailingRouter = new EmbeddingClientRouter(
                props("auto", "text-embedding-v4", failingBase + "/compatible-mode", "sk-key", 10));
        assertThat(autoFailingRouter.provider()).isEqualTo("openai:text-embedding-v4");
        List<float[]> fallbackVectors = autoFailingRouter.embed(List.of("退货"), EmbeddingClient.Kind.QUERY);
        assertThat(fallbackVectors).hasSize(1);
        assertThat(fallbackVectors.get(0)).hasSize(DIM);
        assertThat(autoFailingRouter.provider()).isEqualTo("hash");
        assertThat(autoFailingRouter.isRealEmbedding()).isFalse();

        // Unsupported provider fails fast
        assertThatThrownBy(() -> new EmbeddingClientRouter(
                props("unsupported-provider", "text-embedding-v4",
                        "https://dashscope.aliyuncs.com/compatible-mode", "sk-key", 10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported-provider");

        // provider=auto + MiniMax model (embo-*) + key -> minimax
        RagProperties autoEmbo = props("auto", "embo-01",
                "https://custom-proxy.example.com", "sk-mm", 10);
        EmbeddingClientRouter autoEmboRouter = new EmbeddingClientRouter(autoEmbo);
        assertThat(autoEmboRouter.provider()).isEqualTo("minimax:embo-01");
        assertThat(autoEmboRouter.isRealEmbedding()).isTrue();

        // provider=auto + MiniMax baseUrl + key -> minimax
        RagProperties autoMiniMaxUrl = props("auto", "custom-emb",
                "https://api.minimaxi.com", "sk-mm", 10);
        EmbeddingClientRouter autoMiniMaxUrlRouter = new EmbeddingClientRouter(autoMiniMaxUrl);
        assertThat(autoMiniMaxUrlRouter.provider()).isEqualTo("minimax:custom-emb");
        assertThat(autoMiniMaxUrlRouter.isRealEmbedding()).isTrue();

        // provider=auto + blank key -> hash fallback
        RagProperties autoBlank = props("auto", "text-embedding-v4",
                "https://dashscope.aliyuncs.com/compatible-mode", "", 10);
        EmbeddingClientRouter autoBlankRouter = new EmbeddingClientRouter(autoBlank);
        assertThat(autoBlankRouter.provider()).isEqualTo("hash");
        assertThat(autoBlankRouter.isRealEmbedding()).isFalse();

        // Explicit provider=minimax preserved (with key & missing-key fallback for live test assumeTrue)
        EmbeddingClientRouter miniMaxWithKey = new EmbeddingClientRouter(
                props("minimax", "embo-01", "https://api.minimaxi.com", "sk-mm", 10));
        assertThat(miniMaxWithKey.provider()).isEqualTo("minimax:embo-01");
        assertThat(miniMaxWithKey.isRealEmbedding()).isTrue();

        EmbeddingClientRouter miniMaxNoKey = new EmbeddingClientRouter(
                props("minimax", "embo-01", "https://api.minimaxi.com", "", 10));
        assertThat(miniMaxNoKey.provider()).isEqualTo("hash");
        assertThat(miniMaxNoKey.isRealEmbedding()).isFalse();

        // Explicit provider=hash preserved
        EmbeddingClientRouter hashRouter = new EmbeddingClientRouter(
                props("hash", "text-embedding-v4", "https://dashscope.aliyuncs.com/compatible-mode", "sk-key", 10));
        assertThat(hashRouter.provider()).isEqualTo("hash");
        assertThat(hashRouter.isRealEmbedding()).isFalse();
    }

    @Test
    void defaultsAndEnvExampleExposeBatchSize10AndDashScopeSingleKeyConfig() throws Exception {
        assertThat(new RagProperties().getEmbedding().getBatchSize()).isEqualTo(10);

        Path appYml = Files.exists(Path.of("src/main/resources/application.yml"))
                ? Path.of("src/main/resources/application.yml")
                : Path.of("order-agent-app/src/main/resources/application.yml");
        assertThat(Files.readString(appYml, StandardCharsets.UTF_8))
                .contains("batch-size: ${RAG_EMBEDDING_BATCH_SIZE:10}");

        Path envExample = Files.exists(Path.of(".env.example"))
                ? Path.of(".env.example") : Path.of("../.env.example");
        String envContent = Files.readString(envExample, StandardCharsets.UTF_8);
        assertThat(envContent)
                .contains("LLM_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode")
                .contains("LLM_CHAT_MODEL=qwen-plus")
                .contains("RAG_EMBEDDING_PROVIDER=openai")
                .contains("RAG_EMBEDDING_MODEL=text-embedding-v4")
                .contains("RAG_EMBEDDING_BATCH_SIZE=10");
    }

    private RagProperties props(String provider, String model, String baseUrl, String apiKey, int batchSize) {
        RagProperties properties = new RagProperties();
        properties.getEmbedding().setProvider(provider);
        properties.getEmbedding().setModel(model);
        properties.getEmbedding().setBaseUrl(baseUrl);
        properties.getEmbedding().setApiKey(apiKey);
        properties.getEmbedding().setDimension(DIM);
        properties.getEmbedding().setBatchSize(batchSize);
        properties.getEmbedding().setTimeoutMs(5000);
        return properties;
    }

    private String startServer(String path, ThrowingHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            try {
                handler.handle(exchange);
            } catch (Exception error) {
                byte[] bytes = error.getMessage().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private CapturedRequest capture(HttpExchange exchange) throws IOException {
        byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
        JsonNode body = bodyBytes.length == 0 ? MAPPER.createObjectNode() : MAPPER.readTree(bodyBytes);
        return new CapturedRequest(
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                body);
    }

    private List<String> readInputs(JsonNode body) {
        List<String> inputs = new ArrayList<>();
        for (JsonNode item : body.path("input")) {
            inputs.add(item.asText());
        }
        return inputs;
    }

    private Map<String, Object> buildResponse(List<String> inputs, int dimension, int globalOffset, boolean reverseOrder) {
        List<Map<String, Object>> data = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            double[] vector = new double[dimension];
            vector[0] = globalOffset + i;
            vector[dimension - 1] = globalOffset + i + 100;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("object", "embedding");
            item.put("index", i);
            item.put("embedding", vector);
            data.add(item);
        }
        if (reverseOrder) {
            Collections.reverse(data);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("object", "list");
        response.put("data", data);
        return response;
    }

    private double[] constantVector(int dimension, double value) {
        double[] vector = new double[dimension];
        vector[0] = value;
        return vector;
    }

    private void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private record CapturedRequest(String path, String authorization, JsonNode body) {
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        void handle(HttpExchange exchange) throws Exception;
    }
}
