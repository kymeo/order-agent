package com.orderagent.agent.rag;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OpenAiEmbeddingLiveTest {

    private static final int EXPECTED_DIMENSION = 1536;
    private static final int TIMEOUT_MS = 20_000;

    @Test
    void realOpenAiCompatibleEmbeddingReturns1536DimVectorsWithSemanticSimilarity() throws IOException {
        Map<String, String> dotenv = loadDotEnv();
        String provider = resolveSetting(dotenv, "RAG_EMBEDDING_PROVIDER", "auto");
        String baseUrl = resolveSetting(dotenv, "RAG_EMBEDDING_BASE_URL",
                resolveSetting(dotenv, "LLM_BASE_URL", ""));
        String apiKey = resolveSetting(dotenv, "RAG_EMBEDDING_API_KEY",
                resolveSetting(dotenv, "LLM_API_KEY", ""));
        String model = resolveSetting(dotenv, "RAG_EMBEDDING_MODEL", "text-embedding-v4");
        int batchSize = parsePositiveInt(
                resolveSetting(dotenv, "RAG_EMBEDDING_BATCH_SIZE",
                        String.valueOf(OpenAiCompatibleEmbeddingClient.DEFAULT_BATCH_SIZE)),
                OpenAiCompatibleEmbeddingClient.DEFAULT_BATCH_SIZE);

        boolean hasApiKey = !apiKey.isBlank();
        boolean hasBaseUrl = !baseUrl.isBlank();
        assumeTrue(hasApiKey && hasBaseUrl && isOpenAiTarget(provider, model, baseUrl),
                "OpenAI-compatible embedding endpoint/API key not configured; skipping live OpenAI embedding test");

        OpenAiCompatibleEmbeddingClient client = new OpenAiCompatibleEmbeddingClient(
                baseUrl, apiKey, model, EXPECTED_DIMENSION, batchSize, TIMEOUT_MS);
        assertThat(client.dimension()).isEqualTo(EXPECTED_DIMENSION);
        assertThat(client.provider()).isEqualTo("openai:" + model.trim());

        List<float[]> vectors = client.embed(
                List.of(
                        "七天无理由退货政策与退款到账时间说明",
                        "商品申请退款的条件、审核流程与退货邮费规则",
                        "今天周末天气晴朗，适合去郊外公园徒步爬山"
                ),
                EmbeddingClient.Kind.QUERY);

        assertThat(vectors).hasSize(3);
        for (float[] vector : vectors) {
            assertThat(vector).hasSize(EXPECTED_DIMENSION);
            double norm = l2Norm(vector);
            assertThat(norm).isFinite().isGreaterThan(0.0);
        }

        double relatedSimilarity = cosine(vectors.get(0), vectors.get(1));
        double unrelatedSimilarity = cosine(vectors.get(0), vectors.get(2));
        assertThat(relatedSimilarity).isFinite().isGreaterThan(unrelatedSimilarity);
    }

    static boolean isOpenAiTarget(String provider, String model, String baseUrl) {
        String normalizedProvider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        if ("openai".equals(normalizedProvider)) {
            return true;
        }
        if ("minimax".equals(normalizedProvider) || "hash".equals(normalizedProvider)) {
            return false;
        }
        String normalizedUrl = baseUrl == null ? "" : baseUrl.trim().toLowerCase(Locale.ROOT);
        return !normalizedUrl.isBlank() && !EmbeddingClientRouter.isMiniMaxConfig(model, normalizedUrl);
    }

    private static Map<String, String> loadDotEnv() throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        for (Path candidate : List.of(Path.of("../.env"), Path.of(".env"))) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            for (String rawLine : Files.readAllLines(candidate, StandardCharsets.UTF_8)) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("export ")) {
                    line = line.substring("export ".length()).trim();
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = stripMatchingQuotes(line.substring(eq + 1).trim());
                values.put(key, value);
            }
        }
        return values;
    }

    private static String stripMatchingQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static String resolveSetting(Map<String, String> dotenv, String key, String defaultValue) {
        String sysProp = System.getProperty(key);
        if (sysProp != null && !sysProp.isBlank()) {
            return sysProp.trim();
        }
        String envVar = System.getenv(key);
        if (envVar != null && !envVar.isBlank()) {
            return envVar.trim();
        }
        String fromDotEnv = dotenv.get(key);
        if (fromDotEnv != null && !fromDotEnv.isBlank()) {
            return fromDotEnv.trim();
        }
        return defaultValue;
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static double l2Norm(float[] vector) {
        double sumSq = 0.0;
        for (float v : vector) {
            sumSq += (double) v * v;
        }
        return Math.sqrt(sumSq);
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0.0;
        double normA = l2Norm(a);
        double normB = l2Norm(b);
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
        }
        return dot / (normA * normB);
    }
}
