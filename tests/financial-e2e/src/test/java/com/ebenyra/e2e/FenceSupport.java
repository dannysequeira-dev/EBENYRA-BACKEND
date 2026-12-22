package com.ebenyra.e2e;

import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.platform.TransportProperties;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.infrastructure.recoveryadmission.GateView;
import com.ebenyra.infrastructure.recoveryadmission.HttpFenceLeaseClient;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.springframework.mock.env.MockEnvironment;

/** A fence monitor of a test, which leases from the stand-in control plane and verifies like a service. */
final class FenceSupport {

    private FenceSupport() {}

    private static String argument(String service, String name) {
        String prefix = "--EBENYRA_RECOVERY_" + name + "=";
        return TestControlPlane.shared().arguments(service).stream()
                .filter(argument -> argument.startsWith(prefix))
                .findFirst()
                .orElseThrow()
                .substring(prefix.length());
    }

    /** The configuration of a service as the test deployment gives it. */
    static FenceProperties properties(String service) {
        return new FenceProperties(
                TestControlPlane.ENVIRONMENT,
                TestControlPlane.DEPLOYMENT,
                service,
                TestControlPlane.shared().uri(),
                TestControlPlane.TOKEN,
                argument(service, "STATE_PUBLIC_KEY"),
                0,
                Set.of(argument(service, "TECHNICAL_ROOT_FINGERPRINTS")),
                Set.of(argument(service, "FINANCIAL_ROOT_FINGERPRINTS")),
                1,
                false,
                Duration.ofSeconds(10),
                Duration.ofSeconds(1),
                Duration.ofSeconds(2));
    }

    /** It has asked once, so it holds a lease if the control plane is open and trusted. */
    static FenceMonitor monitor(String service, GateView gate) {
        return monitor(service, gate, false);
    }

    /**
     * @param keepFresh asks again every 300 ms from a daemon thread, as a service does
     */
    static FenceMonitor monitor(String service, GateView gate, boolean keepFresh) {
        FenceProperties properties = properties(service);
        TransportPolicy policy = new TransportPolicy(new TransportProperties(true, null), new MockEnvironment(), null);
        FenceMonitor monitor = new FenceMonitor(
                properties,
                new HttpFenceLeaseClient(properties, policy),
                gate,
                System::nanoTime,
                () -> UUID.randomUUID().toString().replace("-", ""));
        monitor.refresh();
        if (keepFresh) {
            Thread.ofVirtual().start(() -> {
                while (true) {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    monitor.refresh();
                }
            });
        }
        return monitor;
    }
}
