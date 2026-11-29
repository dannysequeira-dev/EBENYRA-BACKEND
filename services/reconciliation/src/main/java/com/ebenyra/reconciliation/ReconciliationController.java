package com.ebenyra.reconciliation;

import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Caller;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operational API. A run is synchronous; scheduling and thresholds await ADR-010. */
@RestController
@RequestMapping("/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationService service;
    private final RunStore store;

    public ReconciliationController(ReconciliationService service, RunStore store) {
        this.service = service;
        this.store = store;
    }

    public record RunRequest(UUID tenantId, UUID bookId) {}

    public record Discrepancies(List<DiscrepancyView> discrepancies) {
        public Discrepancies {
            discrepancies = List.copyOf(discrepancies);
        }
    }

    @PostMapping("/runs")
    public RunView run(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody RunRequest request) {
        caller.require("reconciliation:run");
        return service.run(caller.scope(request.tenantId(), request.bookId()), caller.name());
    }

    @GetMapping("/runs/{runId}")
    public RunView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID runId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("reconciliation:read");
        return store.find(caller.scope(tenantId, bookId), runId).orElseThrow(ApiException::notFound);
    }

    @GetMapping("/discrepancies")
    public Discrepancies discrepancies(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "100") int limit) {
        caller.require("reconciliation:read");
        if (limit < 1 || limit > 500) {
            throw ApiException.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return new Discrepancies(store.discrepancies(caller.scope(tenantId, bookId), limit));
    }
}
