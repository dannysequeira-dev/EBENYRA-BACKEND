package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.TrustRegistration;
import com.ebenyra.recoverycontrol.application.TrustRegistryService;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The permission only lets a caller submit. The two root signatures decide what is valid. */
@RestController
@RequestMapping("/v1/recovery-control")
public class TrustDocumentController {

    private final TrustRegistryService service;

    public TrustDocumentController(TrustRegistryService service) {
        this.service = service;
    }

    public record Submission(
            String document,
            String technicalRootKey,
            String technicalSignature,
            String financialRootKey,
            String financialSignature) {}

    @PostMapping("/trust-documents")
    public TrustRegistration register(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Submission request) {
        caller.require("recovery-control:trust");
        return service.register(
                new SignedTrustDocument(
                        request.document(),
                        request.technicalRootKey(),
                        request.technicalSignature(),
                        request.financialRootKey(),
                        request.financialSignature()),
                caller.name());
    }
}
