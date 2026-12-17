package com.orderagent.agent.rag;

import java.util.List;

/**
 * Embedding abstraction for the policy RAG index (1536-dim by contract).
 * Production uses MiniMax embo-01; offline/tests fall back to deterministic local hashing.
 */
public interface EmbeddingClient {

    enum Kind {
        DB, QUERY
    }

    int dimension();

    String provider();

    List<float[]> embed(List<String> texts, Kind kind);
}
