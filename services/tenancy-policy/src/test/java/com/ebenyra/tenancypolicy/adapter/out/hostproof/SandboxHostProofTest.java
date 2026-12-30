package com.ebenyra.tenancypolicy.adapter.out.hostproof;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.tenancypolicy.domain.DomainProof;
import org.junit.jupiter.api.Test;

class SandboxHostProofTest {

    @Test
    void withoutASuffixNothingIsVerifiedAndTheFailureIsOurs() {
        for (String suffix : new String[] {null, "", "  "}) {
            assertThat(new SandboxHostProof(suffix).lookup("a.example.org", "challenge"))
                    .isEqualTo(DomainProof.Lookup.OUTAGE);
        }
    }

    @Test
    void onlyHostsUnderTheSyntheticSuffixMatch() {
        var proof = new SandboxHostProof("synthetic.test");

        assertThat(proof.lookup("a.synthetic.test", "c")).isEqualTo(DomainProof.Lookup.MATCH);
        assertThat(proof.lookup("asynthetic.test", "c")).isEqualTo(DomainProof.Lookup.NO_ANSWER);
        assertThat(proof.lookup("synthetic.test", "c")).isEqualTo(DomainProof.Lookup.NO_ANSWER);
        assertThat(proof.lookup("synthetic.test.example.org", "c")).isEqualTo(DomainProof.Lookup.NO_ANSWER);
    }
}
