package com.orderagent.agent.web;

import com.orderagent.agent.rag.PolicyIngestService;
import com.orderagent.agent.rag.PolicyRetriever;
import com.orderagent.common.dto.PolicyCitationDto;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/rag")
public class RagRestController {

    private final PolicyRetriever retriever;
    private final PolicyIngestService ingestService;

    public RagRestController(PolicyRetriever retriever, PolicyIngestService ingestService) {
        this.retriever = retriever;
        this.ingestService = ingestService;
    }

    public record RagSearchRequest(String query, String shopId, String orderDate, String mode, Integer topK) {
    }

    @PostMapping("/search")
    public ResponseEntity<?> search(@RequestBody(required = false) RagSearchRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            return badRequest("query is required");
        }
        if (request.shopId() == null || request.shopId().isBlank()) {
            return badRequest("shopId is required");
        }
        if (request.orderDate() == null || request.orderDate().isBlank()) {
            return badRequest("orderDate is required (yyyy-MM-dd)");
        }
        LocalDate orderDate;
        try {
            orderDate = LocalDate.parse(request.orderDate());
        } catch (DateTimeParseException error) {
            return badRequest("orderDate must be yyyy-MM-dd");
        }
        PolicyRetriever.Mode mode;
        try {
            String rawMode = request.mode() == null || request.mode().isBlank()
                    ? "hybrid" : request.mode().trim().toLowerCase(Locale.ROOT);
            mode = PolicyRetriever.Mode.valueOf(rawMode.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            return badRequest("mode must be one of vector, keyword, hybrid");
        }
        int topK = request.topK() == null ? 0 : request.topK();
        List<PolicyCitationDto> citations = retriever.retrieve(request.query().trim(), request.shopId().trim(),
                orderDate, mode, topK);
        return ResponseEntity.ok(citations);
    }

    @PostMapping("/ingest")
    public PolicyIngestService.IngestReport ingest() {
        return ingestService.ingest();
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}
