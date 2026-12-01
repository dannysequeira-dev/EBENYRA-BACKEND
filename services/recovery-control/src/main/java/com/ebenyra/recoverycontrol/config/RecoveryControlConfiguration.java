package com.ebenyra.recoverycontrol.config;

import com.ebenyra.platform.CallerPolicy;
import com.ebenyra.platform.ServiceAuthProperties;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.adapter.out.config.ConfiguredTrustAnchors;
import com.ebenyra.recoverycontrol.adapter.out.crypto.FileKeyStateSigner;
import com.ebenyra.recoverycontrol.application.CheckpointRegistrationService;
import com.ebenyra.recoverycontrol.application.EvidenceService;
import com.ebenyra.recoverycontrol.application.IncidentService;
import com.ebenyra.recoverycontrol.application.LeaseService;
import com.ebenyra.recoverycontrol.application.RecoveryContext;
import com.ebenyra.recoverycontrol.application.TrustRegistryService;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.FenceTiming;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/** The composition root of the recovery control plane. */
@Configuration(proxyBeanMethods = false)
public class RecoveryControlConfiguration {

    /** Always eager: unusable roots must stop the start, not the first submission. */
    @Bean
    @Lazy(false)
    ConfiguredTrustAnchors trustAnchors(RecoveryControlProperties settings) {
        return new ConfiguredTrustAnchors(settings.technicalRootFingerprints(), settings.financialRootFingerprints());
    }

    @Bean
    TrustRegistryService trustRegistryService(
            ControlHeads heads,
            ControlLog log,
            TrustDocuments documents,
            AuthorityKeys keys,
            TrustAnchors anchors,
            UnitOfWork transaction,
            RecoveryControlProperties settings) {
        return new TrustRegistryService(heads, log, documents, keys, anchors, transaction, identity(settings));
    }

    /** One credential must never be able to both register a backup set and attest its verification. */
    @Bean
    @Lazy(false)
    InitializingBean recoveryControlCredentialRules(ServiceAuthProperties auth) {
        return () -> CallerPolicy.requireSeparation(
                auth, "recovery-control:backup-register", "recovery-control:backup-verify");
    }

    @Bean
    CheckpointRegistrationService checkpointRegistrationService(
            ControlHeads heads,
            ControlLog log,
            BackupCheckpoints checkpoints,
            ManifestReader manifests,
            UnitOfWork transaction,
            RecoveryControlProperties settings) {
        return new CheckpointRegistrationService(heads, log, checkpoints, manifests, transaction, identity(settings));
    }

    @Bean
    FenceTiming fenceTiming(RecoveryControlProperties settings) {
        return new FenceTiming(settings.leaseTtl(), settings.transactionTimeout());
    }

    /** Always eager: an unusable key must stop the start. Only the sandbox signer exists. */
    @Bean
    @Lazy(false)
    FileKeyStateSigner stateSigner(RecoveryControlProperties settings) {
        return new FileKeyStateSigner(settings.environment(), settings.stateKeyFile());
    }

    @Bean
    RecoveryContext recoveryContext(ControlHeads heads, Incidents incidents, RecoveryControlProperties settings) {
        return new RecoveryContext(heads, incidents, identity(settings));
    }

    @Bean
    IncidentService incidentService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            BackupCheckpoints checkpoints,
            GateAcknowledgements acknowledgements,
            Watermarks watermarks,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction) {
        return new IncidentService(
                context,
                heads,
                log,
                incidents,
                evidence,
                checkpoints,
                acknowledgements,
                watermarks,
                clock,
                timing,
                transaction);
    }

    @Bean
    EvidenceService evidenceService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            UnitOfWork transaction) {
        return new EvidenceService(context, heads, log, incidents, evidence, transaction);
    }

    @Bean
    LeaseService leaseService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Watermarks watermarks,
            GateAcknowledgements acknowledgements,
            StateSigner signer,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction) {
        return new LeaseService(context, heads, log, watermarks, acknowledgements, signer, clock, timing, transaction);
    }

    private static ControlIdentity identity(RecoveryControlProperties settings) {
        return new ControlIdentity(settings.environment(), settings.deployment());
    }
}
