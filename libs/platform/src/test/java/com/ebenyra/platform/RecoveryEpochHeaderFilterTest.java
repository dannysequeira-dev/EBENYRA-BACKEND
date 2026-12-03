package com.ebenyra.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.platform.core.GateView;
import com.ebenyra.platform.core.LeaseSource;
import com.ebenyra.platform.core.OpeningFixture;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The filter matches a path the way Spring routes it, so that no variant of it skips the epoch check. */
class RecoveryEpochHeaderFilterTest {

    private static final List<String> PATTERNS = List.of(
            "/internal/v1/wallets/*/holds", "/internal/v1/wallets/*/holds/*/capture", "/internal/v1/wallets/*/credits");

    private final OpeningFixture fixture = new OpeningFixture();

    /** A monitor that holds no lease, which every effect command must be refused for. */
    private RecoveryEpochHeaderFilter filter() {
        FenceProperties properties = new FenceProperties(
                OpeningFixture.ENVIRONMENT,
                OpeningFixture.DEPLOYMENT,
                "wallet",
                URI.create("http://control.invalid"),
                "token",
                fixture.state.publicKey(),
                0,
                Set.of(fixture.technicalRoot.fingerprint()),
                Set.of(fixture.financialRoot.fingerprint()),
                1,
                false,
                Duration.ofSeconds(10),
                null,
                null);
        LeaseSource none = (challenge, reported) -> null;
        FenceMonitor monitor = new FenceMonitor(
                properties, none, () -> new GateView.State(0, "FENCED", 0), System::nanoTime, () -> "a".repeat(32));
        return new RecoveryEpochHeaderFilter(monitor, PATTERNS);
    }

    private static MockHttpServletResponse run(RecoveryEpochHeaderFilter filter, String method, String uri)
            throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        if (chain.getRequest() != null) {
            response.setStatus(299);
        }
        return response;
    }

    @Test
    void everyVariantThatSpringRoutesToAnEffectCommandIsChecked() throws Exception {
        RecoveryEpochHeaderFilter filter = filter();
        List<String> variants = List.of(
                "/internal/v1/wallets/abc/holds",
                "/internal/v1/wallets/abc/holds;x=1",
                "/internal/v1/wallets;a=b/abc/holds",
                "/internal/v1/wallets/abc;x=1/holds/h1;y=2/capture",
                "/internal/v1/wallets/abc/%68olds",
                "/internal/v1/%77allets/abc/credits",
                "/internal/v1/wallets/abc/holds/h%31/capture;jsessionid=zz");

        for (String uri : variants) {
            MockHttpServletResponse response = run(filter, "POST", uri);

            assertThat(response.getStatus()).as(uri).isEqualTo(503);
            assertThat(response.getContentAsString()).as(uri).contains("RECOVERY_FENCE_UNAVAILABLE");
        }
    }

    @Test
    void otherPathsAndMethodsPassThrough() throws Exception {
        RecoveryEpochHeaderFilter filter = filter();

        assertThat(run(filter, "POST", "/internal/v1/wallets/abc/other").getStatus())
                .isEqualTo(299);
        assertThat(run(filter, "GET", "/internal/v1/wallets/abc/holds;x=1").getStatus())
                .isEqualTo(299);
        assertThat(run(filter, "POST", "/internal/v1/wallets/abc/holds/h1/other;x=1")
                        .getStatus())
                .isEqualTo(299);
    }
}
