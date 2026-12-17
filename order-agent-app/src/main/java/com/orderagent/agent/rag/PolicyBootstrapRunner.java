package com.orderagent.agent.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Keeps the policy corpus in sync on startup using the hash-incremental ingest, so a fresh database
 * serves cited policy answers without a manual POST /api/rag/ingest call.
 */
@Component
public class PolicyBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PolicyBootstrapRunner.class);

    private final PolicyIngestService ingestService;

    public PolicyBootstrapRunner(PolicyIngestService ingestService) {
        this.ingestService = ingestService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            PolicyIngestService.IngestReport report = ingestService.ingest();
            log.info("Policy corpus ready: total={}, inserted={}, updated={}, skipped={}, provider={}",
                    report.total(), report.inserted(), report.updated(), report.skipped(), report.provider());
        } catch (RuntimeException error) {
            log.warn("Policy corpus bootstrap skipped: {}", error.getMessage());
        }
    }
}
