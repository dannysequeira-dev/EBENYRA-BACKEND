package com.ebenyra.probabilitymodel.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.probabilitymodel.application.ModelService;
import com.ebenyra.probabilitymodel.domain.Coverage;
import com.ebenyra.probabilitymodel.domain.Distribution;
import com.ebenyra.probabilitymodel.domain.ModelVersion;
import com.ebenyra.probabilitymodel.domain.Scenario;
import java.util.ArrayList;
import java.util.Collections;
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

/**
 * Internal API of the models. The tenant and book of a request are claims that the credential must cover. Weights
 * and the denominator are integers written as strings, so that no reader rounds them.
 */
@RestController
@RequestMapping("/internal/v1/models")
public class ModelController {

    private static final String READ = "models:read";
    private static final String WRITE = "models:write";
    private static final String APPROVE = "models:approve";

    private final ModelService service;

    public ModelController(ModelService service) {
        this.service = service;
    }

    public record CreateRequest(UUID tenantId, UUID bookId, String idempotencyKey, String reason, String name) {}

    public record ScenarioInput(Integer home, Integer away, String weight) {}

    public record VersionRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            Integer expectedLatestVersion,
            Coverage coverage,
            String denominator,
            List<ScenarioInput> scenarios,
            String assumptions,
            String source) {
        public VersionRequest {
            // Absent stays absent and is refused by the handler; a present list is copied, null elements included.
            scenarios = scenarios == null ? null : Collections.unmodifiableList(new ArrayList<>(scenarios));
        }
    }

    public record StepRequest(
            UUID tenantId, UUID bookId, String idempotencyKey, String reason, Long expectedRevision) {}

    public record ScenarioView(int home, int away, String weight) {}

    public record VersionView(
            UUID modelId,
            int version,
            UUID versionId,
            String state,
            long revision,
            Coverage coverage,
            String evaluator,
            String denominator,
            List<ScenarioView> scenarios,
            String assumptions,
            String source,
            String artifactHash) {
        public VersionView {
            scenarios = List.copyOf(scenarios);
        }
    }

    @PostMapping
    public ModelService.Receipt create(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody CreateRequest request) {
        return service.create(
                command(
                        caller,
                        WRITE,
                        request.tenantId(),
                        request.bookId(),
                        request.idempotencyKey(),
                        request.reason()),
                request.name());
    }

    @PostMapping("/{modelId}/versions")
    public ModelService.Receipt addVersion(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @RequestBody VersionRequest request) {
        ModelService.Command command = command(
                caller, WRITE, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        if (request.coverage() == null || request.scenarios() == null || request.expectedLatestVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "Coverage, scenarios and expectedLatestVersion are required");
        }
        // Bounded before anything is converted; the domain checks the same bound again.
        if (request.scenarios().size() > Distribution.MAX_SCENARIOS) {
            throw Problem.invalid("INVALID_DISTRIBUTION", "Too many scenarios");
        }
        List<Scenario> scenarios =
                request.scenarios().stream().map(ModelController::scenario).toList();
        return service.addVersion(
                command,
                modelId,
                request.expectedLatestVersion(),
                request.coverage(),
                new Distribution(integer(request.denominator()), scenarios),
                request.assumptions(),
                request.source());
    }

    @PostMapping("/{modelId}/versions/{version}/validate")
    public ModelService.Receipt validate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestBody StepRequest request) {
        return step(caller, WRITE, modelId, version, request, ModelService.Step.VALIDATE);
    }

    @PostMapping("/{modelId}/versions/{version}/approve")
    public ModelService.Receipt approve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestBody StepRequest request) {
        return step(caller, APPROVE, modelId, version, request, ModelService.Step.APPROVE);
    }

    @PostMapping("/{modelId}/versions/{version}/retire")
    public ModelService.Receipt retire(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestBody StepRequest request) {
        return step(caller, APPROVE, modelId, version, request, ModelService.Step.RETIRE);
    }

    @GetMapping("/{modelId}/versions/{version}")
    public VersionView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return view(service.get(read(caller, tenantId, bookId), modelId, version));
    }

    @GetMapping("/{modelId}/versions/{version}/snapshot")
    public VersionView snapshot(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam long eventRevision) {
        return view(service.snapshot(read(caller, tenantId, bookId), modelId, version, eventRevision));
    }

    @GetMapping("/{modelId}/covering")
    public VersionView covering(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam long eventRevision) {
        return view(service.covering(read(caller, tenantId, bookId), modelId, eventRevision));
    }

    @GetMapping("/{modelId}/versions/{version}/history")
    public ModelService.History history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID modelId,
            @PathVariable int version,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "50") int limit) {
        return service.history(read(caller, tenantId, bookId), modelId, version, after, limit);
    }

    private ModelService.Receipt step(
            Caller caller, String permission, UUID modelId, int version, StepRequest request, ModelService.Step step) {
        ModelService.Command command = command(
                caller, permission, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        if (request.expectedRevision() == null) {
            throw Problem.invalid("INVALID_REQUEST", "expectedRevision is required");
        }
        return service.move(command, modelId, version, request.expectedRevision(), step);
    }

    private static ModelService.Command command(
            Caller caller, String permission, UUID tenantId, UUID bookId, String key, String reason) {
        caller.require(permission);
        return new ModelService.Command(caller.scope(tenantId, bookId), caller.name(), key, reason);
    }

    private static Scope read(Caller caller, UUID tenantId, UUID bookId) {
        caller.require(READ);
        return caller.scope(tenantId, bookId);
    }

    private static Scenario scenario(ScenarioInput input) {
        if (input == null || input.home() == null || input.away() == null) {
            throw Problem.invalid("INVALID_DISTRIBUTION", "A scenario states both counts and a weight");
        }
        return new Scenario(input.home(), input.away(), integer(input.weight()));
    }

    private static long integer(String value) {
        if (value == null || !value.matches("[0-9]{1,16}")) {
            throw Problem.invalid("INVALID_DISTRIBUTION", "A weight is a positive integer written as a string");
        }
        return Long.parseLong(value);
    }

    private static VersionView view(ModelVersion version) {
        return new VersionView(
                version.modelId(),
                version.number(),
                version.id(),
                version.state().name(),
                version.revision(),
                version.coverage(),
                ModelVersion.EVALUATOR,
                Long.toString(version.distribution().denominator()),
                version.distribution().scenarios().stream()
                        .map(s -> new ScenarioView(s.home(), s.away(), Long.toString(s.weight())))
                        .toList(),
                version.assumptions(),
                version.source(),
                version.artifactHash());
    }
}
