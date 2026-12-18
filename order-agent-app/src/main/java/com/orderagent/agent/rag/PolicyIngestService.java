package com.orderagent.agent.rag;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.orderagent.agent.config.RagProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Hash-incremental policy corpus ingestion into policy_chunks (pgvector + tsvector).
 */
@Service
public class PolicyIngestService {

    private static final String CORPUS_PATH = "policy/policy_corpus.json";
    private static final String INSERT_IGNORE_SQL = "INSERT INTO policy_chunks (chunk_id, clause_id, shop_id, "
            + "policy_version, effective_date, expiry_date, title, content, content_hash, is_table, embedding, tsv) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS vector), to_tsvector('simple', ?)) "
            + "ON CONFLICT DO NOTHING";

    private static final String UPDATE_SQL = "UPDATE policy_chunks SET "
            + "title = ?, content = ?, content_hash = ?, effective_date = ?, expiry_date = ?, "
            + "is_table = ?, embedding = CAST(? AS vector), tsv = to_tsvector('simple', ?), updated_at = now() "
            + "WHERE chunk_id = ? OR (shop_id = ? AND clause_id = ? AND policy_version = ?)";

    private final JdbcTemplate jdbc;
    private final EmbeddingClient embeddingClient;
    private final RagProperties properties;
    private final ObjectMapper mapper;
    private final ReentrantLock ingestLock = new ReentrantLock();

    public PolicyIngestService(JdbcTemplate jdbc, EmbeddingClient embeddingClient, RagProperties properties) {
        this.jdbc = jdbc;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public record IngestReport(int total, int inserted, int updated, int skipped, int embedded, String provider) {
    }

    private record Corpus(List<PolicyChunkSpec> chunks) {
    }

    public IngestReport ingest() {
        return ingest(loadCorpus(), false);
    }

    public IngestReport ingest(List<PolicyChunkSpec> specs, boolean force) {
        ingestLock.lock();
        try {
            return doIngest(specs, force);
        } finally {
            ingestLock.unlock();
        }
    }

    private IngestReport doIngest(List<PolicyChunkSpec> specs, boolean force) {
        Map<String, String> existing = new HashMap<>();
        jdbc.query("SELECT shop_id, policy_version, clause_id, content_hash FROM policy_chunks", resultSet -> {
            existing.put(key(resultSet.getString(1), resultSet.getString(2), resultSet.getString(3)),
                    resultSet.getString(4));
        });

        List<PolicyChunkSpec> pending = new ArrayList<>();
        List<String> pendingHashes = new ArrayList<>();
        int skipped = 0;
        for (PolicyChunkSpec spec : specs) {
            String hash = contentHash(spec);
            String previous = existing.get(key(spec.shopId(), spec.policyVersion(), spec.clauseId()));
            if (!force && hash.equals(previous)) {
                skipped++;
                continue;
            }
            pending.add(spec);
            pendingHashes.add(hash);
        }

        int inserted = 0;
        int updated = 0;
        int embedded = 0;
        int batchSize = Math.max(1, properties.getEmbedding().getBatchSize());
        for (int start = 0; start < pending.size(); start += batchSize) {
            int end = Math.min(pending.size(), start + batchSize);
            List<PolicyChunkSpec> batch = pending.subList(start, end);
            List<String> texts = batch.stream().map(spec -> spec.title() + "\n" + spec.content()).toList();
            List<float[]> vectors = embeddingClient.embed(texts, EmbeddingClient.Kind.DB);
            if (vectors.size() != batch.size()) {
                throw new IllegalStateException("Embedding count mismatch: expected " + batch.size()
                        + " but got " + vectors.size());
            }
            embedded += batch.size();
            for (int i = 0; i < batch.size(); i++) {
                PolicyChunkSpec spec = batch.get(i);
                boolean exists = existing.containsKey(key(spec.shopId(), spec.policyVersion(), spec.clauseId()));
                upsert(spec, pendingHashes.get(start + i), vectors.get(i));
                if (exists) {
                    updated++;
                } else {
                    inserted++;
                }
            }
        }
        return new IngestReport(specs.size(), inserted, updated, skipped, embedded, embeddingClient.provider());
    }

    private List<PolicyChunkSpec> loadCorpus() {
        try (InputStream input = new ClassPathResource(CORPUS_PATH).getInputStream()) {
            Corpus corpus = mapper.readValue(input, Corpus.class);
            return corpus.chunks() == null ? List.of() : corpus.chunks();
        } catch (IOException error) {
            throw new IllegalStateException("Failed to read policy corpus " + CORPUS_PATH, error);
        }
    }

    private void upsert(PolicyChunkSpec spec, String hash, float[] vector) {
        String chunkId = spec.shopId() + ":" + spec.policyVersion() + ":" + spec.clauseId();
        String vectorText = vectorLiteral(vector);
        String tsvText = PolicyTextTokenizer.bigramText(spec.title() + " " + spec.content());
        // policy_chunks carries two unique indexes (PK chunk_id and UNIQUE(shop_id, clause_id, policy_version)).
        // Targetless ON CONFLICT DO NOTHING absorbs races on either index cleanly, then UPDATE refreshes content.
        int inserted = jdbc.update(INSERT_IGNORE_SQL,
                chunkId, spec.clauseId(), spec.shopId(), spec.policyVersion(),
                spec.effectiveDate(), spec.expiryDate(), spec.title(), spec.content(),
                hash, spec.isTable(), vectorText, tsvText);
        if (inserted == 0) {
            jdbc.update(UPDATE_SQL,
                    spec.title(), spec.content(), hash, spec.effectiveDate(), spec.expiryDate(),
                    spec.isTable(), vectorText, tsvText,
                    chunkId, spec.shopId(), spec.clauseId(), spec.policyVersion());
        }
    }

    static String contentHash(PolicyChunkSpec spec) {
        String payload = String.join("\n",
                spec.shopId(), spec.clauseId(), spec.policyVersion(),
                spec.effectiveDate().toString(),
                spec.expiryDate() == null ? "" : spec.expiryDate().toString(),
                spec.title(), spec.content(), Boolean.toString(spec.isTable()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 not available", error);
        }
    }

    static String vectorLiteral(float[] vector) {
        StringBuilder builder = new StringBuilder(vector.length * 12 + 2).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(Float.toString(vector[i]));
        }
        return builder.append(']').toString();
    }

    private static String key(String shopId, String policyVersion, String clauseId) {
        return shopId + '|' + policyVersion + '|' + clauseId;
    }
}
