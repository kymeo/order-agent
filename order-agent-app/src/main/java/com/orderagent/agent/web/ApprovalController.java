package com.orderagent.agent.web;

import com.orderagent.agent.approval.ApprovalConflictException;
import com.orderagent.agent.approval.ApprovalDecisionResult;
import com.orderagent.agent.approval.ApprovalNotFoundException;
import com.orderagent.agent.approval.ApprovalService;
import com.orderagent.common.dto.ApprovalDecisionRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> list(@RequestParam(required = false) String status) {
        return Mono.fromCallable(() -> approvalService.list(status))
                .subscribeOn(Schedulers.boundedElastic())
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .onErrorResume(IllegalArgumentException.class,
                        error -> Mono.just(ResponseEntity.badRequest().body(Map.of("error", error.getMessage()))));
    }

    @PostMapping(value = "/{approvalId}/decision", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> decide(@PathVariable String approvalId,
                                          @RequestBody(required = false) ApprovalDecisionRequest request) {
        return Mono.fromCallable(() -> approvalService.decide(approvalId, request))
                .subscribeOn(Schedulers.boundedElastic())
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .onErrorResume(ApprovalNotFoundException.class,
                        error -> Mono.just(ResponseEntity.status(404).body(Map.of("error", error.getMessage()))))
                .onErrorResume(ApprovalConflictException.class, error -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("error", "Approval already decided");
                    body.put("approval", error.existing());
                    return Mono.just(ResponseEntity.status(409).body(body));
                })
                .onErrorResume(IllegalArgumentException.class,
                        error -> Mono.just(ResponseEntity.badRequest().body(Map.of("error", error.getMessage()))));
    }
}
