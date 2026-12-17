package com.orderagent.agent.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic offline embedding: hashes token bigrams into a fixed-size L2-normalised vector.
 * Used by tests and as auto-fallback when the embedding API is unavailable.
 */
public final class HashingEmbeddingClient implements EmbeddingClient {

    private final int dimension;

    public HashingEmbeddingClient(int dimension) {
        this.dimension = dimension;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String provider() {
        return "hash";
    }

    @Override
    public List<float[]> embed(List<String> texts, Kind kind) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embedOne(text));
        }
        return vectors;
    }

    private float[] embedOne(String text) {
        float[] vector = new float[dimension];
        for (String token : PolicyTextTokenizer.tokens(text)) {
            int index = Math.floorMod(token.hashCode(), dimension);
            vector[index] += 1.0f;
        }
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        if (norm > 0) {
            float inverse = (float) (1.0 / Math.sqrt(norm));
            for (int i = 0; i < dimension; i++) {
                vector[i] *= inverse;
            }
        }
        return vector;
    }
}
