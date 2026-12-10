package com.ebenyra.recoverycontrol.config;

import com.ebenyra.recoverycontrol.adapter.out.anchor.SandboxFileHeadAnchor;
import com.ebenyra.recoverycontrol.adapter.out.crypto.FileKeyAnchorSigner;
import com.ebenyra.recoverycontrol.adapter.out.metrics.MicrometerAnchorMetrics;
import com.ebenyra.recoverycontrol.application.AnchorService;
import com.ebenyra.recoverycontrol.application.port.AnchorMetrics;
import com.ebenyra.recoverycontrol.application.port.AnchorSigner;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.HeadAnchor;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the anchor. With it off, the use case is inert and the metrics say so. */
@Configuration(proxyBeanMethods = false)
public class AnchorConfiguration {

    @Bean
    @ConditionalOnBooleanProperty("ebenyra.recovery-control.anchor.enabled")
    HeadAnchor headAnchor(AnchorProperties anchor) {
        return new SandboxFileHeadAnchor(Path.of(anchor.sandboxFile()), anchor.publicKey());
    }

    @Bean
    @ConditionalOnBooleanProperty("ebenyra.recovery-control.anchor.enabled")
    AnchorSigner anchorSigner(RecoveryControlProperties settings, AnchorProperties anchor) {
        return new FileKeyAnchorSigner(settings.environment(), anchor.signingKeyFile());
    }

    @Bean
    AnchorMetrics anchorMetrics(MeterRegistry meters, AnchorProperties anchor) {
        return new MicrometerAnchorMetrics(meters, anchor.enabled());
    }

    @Bean
    AnchorService anchorService(
            org.springframework.beans.factory.ObjectProvider<HeadAnchor> anchor,
            org.springframework.beans.factory.ObjectProvider<AnchorSigner> signer,
            ControlLog log,
            ControlClock clock,
            RecoveryControlProperties identity,
            AnchorMetrics metrics,
            AnchorProperties settings) {
        return new AnchorService(
                anchor.getIfAvailable(),
                signer.getIfAvailable(),
                log,
                clock,
                new ControlIdentity(identity.environment(), identity.deployment()),
                metrics,
                settings.verifyEvery(),
                settings.grace());
    }
}
