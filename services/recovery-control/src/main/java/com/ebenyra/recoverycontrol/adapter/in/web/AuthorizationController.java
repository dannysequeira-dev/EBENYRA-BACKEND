package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.ApprovalReceipt;
import com.ebenyra.recoverycontrol.application.ApprovalService;
import com.ebenyra.recoverycontrol.application.IncidentView;
import com.ebenyra.recoverycontrol.application.RecoveryPermissions;
import com.ebenyra.recoverycontrol.application.ReopenService;
import com.ebenyra.recoverycontrol.application.RevocationReceipt;
import com.ebenyra.recoverycontrol.application.RevocationService;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * For approvals and revocations the permission only allows submission: the signature is the
 * authorization. Reopening is a separate, deliberate request of an operator.
 */
@RestController
@RequestMapping("/v1/recovery-control")
public class AuthorizationController {

    private final ApprovalService approvals;
    private final ReopenService reopening;
    private final RevocationService revocations;

    public AuthorizationController(ApprovalService approvals, ReopenService reopening, RevocationService revocations) {
        this.approvals = approvals;
        this.reopening = reopening;
        this.revocations = revocations;
    }

    /**
     * @param statement Base64 of the canonical statement
     * @param signature Base64 of the Ed25519 signature over exactly those bytes
     */
    public record Signed(String statement, String signature) {}

    @PostMapping("/incidents/{id}/approvals")
    public ApprovalReceipt approve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody Signed request) {
        caller.require(RecoveryPermissions.APPROVAL_SUBMIT);
        return approvals.submit(id, Requests.bytes(request.statement()), signature(request), caller.name());
    }

    @PostMapping("/incidents/{id}/reopen")
    public IncidentView reopen(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        caller.require(RecoveryPermissions.OPERATE);
        return reopening.reopen(id, caller.name());
    }

    @PostMapping("/revocations")
    public RevocationReceipt revoke(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Signed request) {
        caller.require(RecoveryPermissions.REVOKE);
        return revocations.revoke(Requests.bytes(request.statement()), signature(request), caller.name());
    }

    private static String signature(Signed request) {
        if (request.signature() == null || request.signature().length() > 200) {
            throw Problem.invalid("INVALID_REQUEST", "A signature is required");
        }
        return request.signature();
    }
}
