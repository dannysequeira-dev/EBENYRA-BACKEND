package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.ApprovalReceipt;
import com.ebenyra.recoverycontrol.application.LiftService;
import com.ebenyra.recoverycontrol.application.RecoveryPermissions;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The governed lift of a quarantine (ADR-021), only while the current incident reconciles. The permission to approve
 * only allows submission: the signature is the authorization. Authorizing decides nothing about money and lifts
 * nothing: Transactions verifies the authorization for itself and records the lift in its own database.
 */
@RestController
@RequestMapping("/v1/recovery-control")
public class LiftController {

    private final LiftService lifts;

    public LiftController(LiftService lifts) {
        this.lifts = lifts;
    }

    private static String finding(String findingId) {
        if (!findingId.matches("[A-Za-z0-9._+-]{1,64}")) {
            throw Problem.invalid("INVALID_REQUEST", "A finding is named by up to 64 letters, digits and . _ + -");
        }
        return findingId;
    }

    /** The operator asks for the request of a lift. The control plane builds it from the evidence it kept. */
    @PostMapping("/incidents/{id}/lifts/{findingId}")
    public LiftService.Binding request(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @PathVariable String findingId) {
        caller.require(RecoveryPermissions.OPERATE);
        return lifts.request(id, finding(findingId), caller.name());
    }

    @GetMapping("/incidents/{id}/lifts/{findingId}/binding")
    public LiftService.Binding binding(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @PathVariable String findingId) {
        caller.require(RecoveryPermissions.READ);
        return lifts.binding(id, finding(findingId));
    }

    @PostMapping("/incidents/{id}/lifts/{findingId}/approvals")
    public ApprovalReceipt approve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @PathVariable String findingId,
            @RequestBody AuthorizationController.Signed request) {
        caller.require(RecoveryPermissions.APPROVAL_SUBMIT);
        if (request.signature() == null || request.signature().length() > 200) {
            throw Problem.invalid("INVALID_REQUEST", "A signature is required");
        }
        return lifts.approve(
                id, finding(findingId), Requests.bytes(request.statement()), request.signature(), caller.name());
    }

    @PostMapping("/incidents/{id}/lifts/{findingId}/authorize")
    public LiftVerifier.Proof authorize(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @PathVariable String findingId) {
        caller.require(RecoveryPermissions.OPERATE);
        return lifts.authorize(id, finding(findingId), caller.name());
    }
}
