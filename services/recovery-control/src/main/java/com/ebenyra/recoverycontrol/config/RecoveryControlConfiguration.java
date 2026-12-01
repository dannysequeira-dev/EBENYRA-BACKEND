package com.ebenyra.recoverycontrol.config;

import com.ebenyra.platform.CallerPolicy;
import com.ebenyra.platform.ServiceAuthProperties;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.adapter.out.config.ConfiguredTrustAnchors;
import com.ebenyra.recoverycontrol.application.CheckpointRegistrationService;
import com.ebenyra.recoverycontrol.application.TrustRegistryService;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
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

    private static ControlIdentity identity(RecoveryControlProperties settings) {
        return new ControlIdentity(settings.environment(), settings.deployment());
    }
}
