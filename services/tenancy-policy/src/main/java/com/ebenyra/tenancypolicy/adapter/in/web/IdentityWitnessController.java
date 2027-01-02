package com.ebenyra.tenancypolicy.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.IdentityWitnessService;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Takes the signed statement that clears a false alarm of the identity witness. */
@RestController
@RequestMapping("/internal/v1/tenancy")
public class IdentityWitnessController {

    public record Clearing(String statement, String firstSignature, String secondSignature) {}

    private final IdentityWitnessService witness;

    public IdentityWitnessController(IdentityWitnessService witness) {
        this.witness = witness;
    }

    @PostMapping("/identity-witness/clearing")
    public Map<String, String> clear(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Clearing clearing) {
        if (!caller.has("tenancy:witness.clear")) {
            throw Problem.forbidden();
        }
        witness.lift(clearing.statement(), clearing.firstSignature(), clearing.secondSignature());
        return Map.of("status", "CLEARED");
    }

    /** Asked by S02 after a restore. */
    @GetMapping("/subject-security")
    public IdentityWitnessService.SubjectSecurity subjectSecurity(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam(required = false) UUID after) {
        return witness.subjectSecurity(Requests.workload(caller), after);
    }
}
