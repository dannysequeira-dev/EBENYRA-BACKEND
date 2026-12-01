package com.ebenyra.recoverycontrol.config;

import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.adapter.out.config.ConfiguredTrustAnchors;
import com.ebenyra.recoverycontrol.application.TrustRegistryService;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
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
        return new TrustRegistryService(
                heads, log, documents, keys, anchors, transaction, settings.environment(), settings.deployment());
    }
}
