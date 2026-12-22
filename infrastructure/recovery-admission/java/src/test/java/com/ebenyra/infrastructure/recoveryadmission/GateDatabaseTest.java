package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The gate pool has no default: a service without its gate credential does not start, and the credential is never logged. */
class GateDatabaseTest {

    private static final String URL = "jdbc:postgresql://localhost:5432/db_wallet";

    @Test
    void aMissingUrlUserOrPasswordIsRefusedBeforeAnyConnectionIsOpened() {
        for (GateDatabaseProperties missing : new GateDatabaseProperties[] {
            new GateDatabaseProperties(null, "wallet_gate", "secret", 0),
            new GateDatabaseProperties(URL, null, "secret", 0),
            new GateDatabaseProperties(URL, "wallet_gate", null, 0),
            new GateDatabaseProperties("", "wallet_gate", "secret", 0),
            new GateDatabaseProperties(URL, " ", "secret", 0),
            new GateDatabaseProperties(URL, "wallet_gate", "", 0)
        }) {
            assertThatThrownBy(() -> GateDatabase.open(missing))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("The gate role is not configured");
        }
    }

    @Test
    void thePoolIsSmallByDefaultAndBounded() {
        assertThat(new GateDatabaseProperties(URL, "wallet_gate", "secret", 0).maxPoolSize())
                .isEqualTo(2);
        assertThatThrownBy(() -> new GateDatabaseProperties(URL, "wallet_gate", "secret", -1))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new GateDatabaseProperties(URL, "wallet_gate", "secret", 6))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theCredentialIsNeverPrinted() {
        assertThat(new GateDatabaseProperties(URL, "wallet_gate", "secret", 0).toString())
                .contains("wallet_gate")
                .doesNotContain("secret");
    }

    @Test
    void anOpenedPoolDoesNotConnectUntilItIsUsed() {
        // The database does not exist here: opening must not fail, so that an unreachable database leaves a service
        // fenced and not crashed; the first use fails.
        try (GateDatabase gate = GateDatabase.open(new GateDatabaseProperties(URL, "wallet_gate", "secret", 1))) {
            assertThat(gate.jdbc()).isNotNull();
        }
    }
}
