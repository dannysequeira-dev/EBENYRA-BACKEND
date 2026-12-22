package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.CheckpointRegistration;
import com.ebenyra.recoverycontrol.application.CheckpointRegistrationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Registration and verification take two permissions that no credential may hold together. */
@RestController
@RequestMapping("/v1/recovery-control/checkpoints/registrations")
public class CheckpointController {

    private final CheckpointRegistrationService service;

    public CheckpointController(CheckpointRegistrationService service) {
        this.service = service;
    }

    /** @param manifest Base64 of the canonical manifest bytes */
    public record Registration(String manifest) {}

    /** @param outcome {@code VERIFIED} or {@code FAILED} */
    public record Verification(String verificationReportDigest, String outcome) {}

    @PostMapping
    public CheckpointRegistration register(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Registration request) {
        caller.require("recovery-control:backup-register");
        return service.register(Requests.bytes(request.manifest()), caller.name());
    }

    /** The registered set at a sequence. A tool that restores compares its manifest digest with this one. */
    @GetMapping("/by-sequence/{sequence}")
    public CheckpointRegistration registeredAt(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable long sequence) {
        caller.require("recovery-control:read");
        return service.registeredAt(sequence);
    }

    @PostMapping("/{digest}/verification")
    public CheckpointRegistration verify(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String digest,
            @RequestBody Verification request) {
        caller.require("recovery-control:backup-verify");
        boolean verified = "VERIFIED".equals(request.outcome());
        if (!verified && !"FAILED".equals(request.outcome())) {
            throw Problem.invalid("INVALID_REQUEST", "The outcome is VERIFIED or FAILED");
        }
        return service.verify(
                Requests.digest(digest), Requests.digest(request.verificationReportDigest()), verified, caller.name());
    }
}
