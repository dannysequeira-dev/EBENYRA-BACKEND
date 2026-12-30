package com.ebenyra.tenancypolicy.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Usable state, activation conditions, host names and what a lookup does to a binding. */
class RulesTest {

    private static final ActivationConditions.Facts READY =
            new ActivationConditions.Facts(true, true, true, true, List.of(), true, OptionalInt.of(2), List.of());

    @Test
    void everyMissingConditionIsNamed() {
        assertThat(ActivationConditions.unmet(READY)).isEmpty();
        assertThat(ActivationConditions.unmet(new ActivationConditions.Facts(
                        false, false, false, false, List.of("k"), false, OptionalInt.empty(), List.of("w"))))
                .containsExactly(
                        "TENANT_NOT_ACTIVE",
                        "OPERATOR_NOT_ACTIVE",
                        "REALM_MISSING",
                        "JURISDICTION_MISSING",
                        "POLICY_UNRESOLVED k",
                        "NO_AVAILABLE_PRODUCT",
                        "ADMINISTRATORS_UNCONFIRMED",
                        "SCOPE_ROLLOUT_MISSING w");
        assertThat(ActivationConditions.unmet(new ActivationConditions.Facts(
                        true, true, true, true, List.of(), true, OptionalInt.of(1), List.of())))
                .containsExactly("ADMINISTRATORS_UNCONFIRMED");
    }

    @Test
    void theUsableStateIsTheStrictestAndOnlyConfirmedRecordsAreActive() {
        for (TenantState tenant : TenantState.values()) {
            for (PartyState operator : PartyState.values()) {
                for (BookState book : BookState.values()) {
                    UsableState usable = UsableState.of(tenant, operator, book, true);
                    assertThat(usable == UsableState.ACTIVE)
                            .isEqualTo(tenant == TenantState.ACTIVE
                                    && operator == PartyState.ACTIVE
                                    && book == BookState.ACTIVE);
                    assertThat(UsableState.of(tenant, operator, book, false)).isNotEqualTo(UsableState.ACTIVE);
                }
            }
        }
        assertThat(UsableState.of(TenantState.ACTIVE, null, BookState.ACTIVE, true))
                .isEqualTo(UsableState.DRAFT);
    }

    @Test
    void onlyOrdinaryHostNamesCanBeBound() {
        List<String> reserved = List.of("ebenyra.com");
        assertThat(HostName.normalize("Portal.Example.ORG.", reserved)).isEqualTo("portal.example.org");
        for (String refused : new String[] {
            "localhost",
            "example",
            "a.local",
            "a.internal",
            "127.0.0.1",
            "a.0x7f",
            "co.uk",
            "ebenyra.com",
            "x.ebenyra.com",
            "-a.example.org",
            "a..example.org",
            "a_b.example.org",
            "*.example.org",
            "a.example.org:443",
            "example.org/path",
            "",
            null
        }) {
            assertThatThrownBy(() -> HostName.normalize(refused, reserved))
                    .as(String.valueOf(refused))
                    .isInstanceOf(Problem.class);
        }
    }

    @Test
    void failuresDegradeAHostOnlyWhenConfirmedOrProlonged() {
        Instant start = Instant.parse("2026-12-30T00:00:00Z");
        DomainBinding pending = new DomainBinding(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "a.example.org",
                null,
                DomainState.PENDING_PROOF,
                "c",
                1,
                null,
                null,
                null,
                null);
        DomainBinding verified = DomainProof.after(pending, DomainProof.Lookup.MATCH, start);
        assertThat(verified.state()).isEqualTo(DomainState.VERIFIED);
        assertThat(verified.version()).isEqualTo(2);

        assertThat(DomainProof.after(verified, DomainProof.Lookup.MISMATCH, start)
                        .state())
                .isEqualTo(DomainState.FAILING);
        DomainBinding silent = DomainProof.after(verified, DomainProof.Lookup.NO_ANSWER, start);
        assertThat(silent.state()).isEqualTo(DomainState.VERIFIED);
        assertThat(DomainProof.after(silent, DomainProof.Lookup.NO_ANSWER, start.plusSeconds(3600))
                        .state())
                .isEqualTo(DomainState.FAILING);

        DomainBinding outage = DomainProof.after(verified, DomainProof.Lookup.OUTAGE, start);
        assertThat(DomainProof.after(outage, DomainProof.Lookup.OUTAGE, start.plusSeconds(5 * 3600))
                        .state())
                .isEqualTo(DomainState.VERIFIED);
        assertThat(DomainProof.after(outage, DomainProof.Lookup.OUTAGE, start.plusSeconds(6 * 3600))
                        .state())
                .isEqualTo(DomainState.FAILING);

        DomainBinding released = verified.released(start);
        assertThat(DomainProof.after(released, DomainProof.Lookup.MATCH, start)).isEqualTo(released);
    }

    @Test
    void bundleKeysAreCanonical() {
        UUID id = UUID.randomUUID();
        assertThat(BundleRef.parse("BOOK:" + id).key()).isEqualTo("BOOK:" + id);
        assertThat(BundleRef.parse("PLATFORM").global()).isTrue();
        for (String refused : new String[] {
            "PLATFORM:x",
            "BOOK",
            "BOOK:1",
            "BOOK:" + id.toString().toUpperCase(java.util.Locale.ROOT),
            "JURISDICTION:ar",
            "OTHER:x",
            "A:B:C"
        }) {
            assertThatThrownBy(() -> BundleRef.parse(refused)).as(refused).isInstanceOf(Problem.class);
        }
    }
}
