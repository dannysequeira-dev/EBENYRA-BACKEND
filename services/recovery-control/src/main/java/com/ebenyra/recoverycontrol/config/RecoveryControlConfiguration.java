package com.ebenyra.recoverycontrol.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.recoverycontrol.adapter.out.config.ConfiguredTrustAnchors;
import com.ebenyra.recoverycontrol.adapter.out.crypto.FileKeyStateSigner;
import com.ebenyra.recoverycontrol.application.AnchorService;
import com.ebenyra.recoverycontrol.application.ApprovalService;
import com.ebenyra.recoverycontrol.application.ApprovalVoiding;
import com.ebenyra.recoverycontrol.application.CheckpointRegistrationService;
import com.ebenyra.recoverycontrol.application.CurrentAuthorities;
import com.ebenyra.recoverycontrol.application.EvidenceService;
import com.ebenyra.recoverycontrol.application.IncidentService;
import com.ebenyra.recoverycontrol.application.LeaseService;
import com.ebenyra.recoverycontrol.application.LiftService;
import com.ebenyra.recoverycontrol.application.RecoveryContext;
import com.ebenyra.recoverycontrol.application.RefusalAudit;
import com.ebenyra.recoverycontrol.application.ReopenService;
import com.ebenyra.recoverycontrol.application.RevocationService;
import com.ebenyra.recoverycontrol.application.TrustRegistryService;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.Lifts;
import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.application.port.RegressionMetrics;
import com.ebenyra.recoverycontrol.application.port.Revocations;
import com.ebenyra.recoverycontrol.application.port.RunTickets;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.FenceTiming;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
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

    /**
     * The limits of the database are the validated limits of this configuration: the migrations write them into
     * {@code recovery_limits} as the owner role (the afterMigrate callback), so the runtime role never states them.
     */
    @Bean
    FlywayConfigurationCustomizer recoveryLimitsForMigration(RecoveryControlProperties settings) {
        return flyway -> flyway.placeholders(settings.migrationPlaceholders());
    }

    @Bean
    TrustRegistryService trustRegistryService(
            ControlHeads heads,
            ControlLog log,
            TrustDocuments documents,
            AuthorityKeys keys,
            TrustAnchors anchors,
            ApprovalVoiding voiding,
            UnitOfWork transaction,
            RecoveryControlProperties settings) {
        return new TrustRegistryService(heads, log, documents, keys, anchors, voiding, transaction, identity(settings));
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
            ApprovalVoiding voiding,
            FenceTiming timing,
            RecoveryControlProperties settings,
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
                voiding,
                timing,
                settings.evidenceLimits(),
                transaction);
    }

    @Bean
    EvidenceService evidenceService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            RunTickets tickets,
            ApprovalVoiding voiding,
            ControlClock clock,
            UnitOfWork transaction,
            RecoveryControlProperties settings) {
        return new EvidenceService(
                context,
                heads,
                log,
                incidents,
                evidence,
                tickets,
                voiding,
                settings.evidenceLimits(),
                settings.ticketLimits(),
                clock,
                transaction);
    }

    @Bean
    LeaseService leaseService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            Approvals approvals,
            Incidents incidents,
            ControlHeads heads,
            ControlLog log,
            Watermarks watermarks,
            GateAcknowledgements acknowledgements,
            RegressionMetrics regressions,
            StateSigner signer,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction,
            AnchorService anchor) {
        return new LeaseService(
                context,
                authorities,
                approvals,
                incidents,
                heads,
                log,
                watermarks,
                acknowledgements,
                regressions,
                signer,
                clock,
                timing,
                transaction,
                anchor);
    }

    @Bean
    ApprovalVoiding approvalVoiding(Approvals approvals, ControlLog log) {
        return new ApprovalVoiding(approvals, log);
    }

    @Bean
    CurrentAuthorities currentAuthorities(
            TrustDocuments documents, TrustAnchors anchors, Revocations revocations, ControlClock clock) {
        return new CurrentAuthorities(documents, anchors, revocations, clock);
    }

    @Bean
    RefusalAudit refusalAudit(ControlLog log, UnitOfWork transaction) {
        return new RefusalAudit(log, transaction);
    }

    @Bean
    ApprovalService approvalService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            ApprovalVoiding voiding,
            RefusalAudit audit,
            Approvals approvals,
            ControlLog log,
            UnitOfWork transaction) {
        return new ApprovalService(context, authorities, voiding, audit, approvals, log, transaction);
    }

    @Bean
    LiftService liftService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            RefusalAudit audit,
            Lifts lifts,
            IncidentEvidence evidence,
            ControlLog log,
            StateSigner signer,
            ControlClock clock,
            UnitOfWork transaction) {
        return new LiftService(context, authorities, audit, lifts, evidence, log, signer, clock, transaction);
    }

    @Bean
    ReopenService reopenService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            RefusalAudit audit,
            Approvals approvals,
            IncidentEvidence evidence,
            Incidents incidents,
            ControlHeads heads,
            ControlLog log,
            UnitOfWork transaction) {
        return new ReopenService(context, authorities, audit, approvals, evidence, incidents, heads, log, transaction);
    }

    @Bean
    RevocationService revocationService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            TrustAnchors anchors,
            ApprovalVoiding voiding,
            RefusalAudit audit,
            IncidentService incidents,
            Approvals approvals,
            AuthorityKeys keys,
            Revocations revocations,
            ControlLog log,
            UnitOfWork transaction) {
        return new RevocationService(
                context,
                authorities,
                anchors,
                voiding,
                audit,
                incidents,
                approvals,
                keys,
                revocations,
                log,
                transaction);
    }

    private static ControlIdentity identity(RecoveryControlProperties settings) {
        return new ControlIdentity(settings.environment(), settings.deployment());
    }
}
