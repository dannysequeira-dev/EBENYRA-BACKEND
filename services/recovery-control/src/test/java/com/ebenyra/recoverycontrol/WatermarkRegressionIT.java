package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.infrastructure.recoveryadmission.LeaseSource;
import com.ebenyra.recoverycontrol.application.LeaseService;
import com.ebenyra.recoverycontrol.domain.WatermarkRegression;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A service whose watermark is behind the floor that was signed for it in the same epoch is fenced (ADR-019 M5).
 * Three cases are told apart: an earlier epoch (refused by admission, not a regression), the same epoch below the
 * floor (detected here) and the same epoch restored within the last lease interval (not detectable).
 */
class WatermarkRegressionIT {

    private static final String CODE = "RECOVERY_WATERMARK_REGRESSION";

    private ControlHarness control;
    private RecoveryDriver driver;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_watermark_regression");
        control.registerTrust();
        driver = new RecoveryDriver(control);
        driver.toOpen();
        assertThat(driver.leased("wallet", 1, "OPEN", 100).watermarkFloor()).isEqualTo(100);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private void refused(String service, long gateEpoch, long watermark) {
        driver.lease(service, RecoveryDriver.challenge(), gateEpoch, "OPEN", watermark)
                .refused(409, CODE);
    }

    private long entries() {
        return Long.parseLong(control.value("SELECT count(*) FROM control_log WHERE kind = 'WATERMARK_REGRESSION'"));
    }

    private long counter(String service) {
        return Math.round(control.bean(MeterRegistry.class)
                .counter("ebenyra.recovery.watermark.regression", "participant", service)
                .count());
    }

    private long active(String service) {
        return Math.round(control.bean(MeterRegistry.class)
                .get("ebenyra.recovery.watermark.regression.active")
                .tag("participant", service)
                .gauge()
                .value());
    }

    @Test
    void theCodeIsTheOneThatTheServicesAreTold() {
        assertThat(LeaseService.REGRESSION).isEqualTo(LeaseSource.WATERMARK_REGRESSION);
    }

    @Test
    void aReportBelowTheFloorOfTheSameEpochIsRefusedLoggedAndCounted() {
        assertThat(active("wallet")).isZero();

        refused("wallet", 1, 60);

        assertThat(entries()).isEqualTo(1);
        assertThat(control.value(
                        "SELECT convert_from(body, 'UTF8') FROM control_log" + " WHERE kind = 'WATERMARK_REGRESSION'"))
                .contains("service=wallet", "epoch=1", "reported=60", "floor=100");
        assertThat(control.value("SELECT concat(regression_first_reported, ' ', regression_latest_reported, ' ',"
                        + " regression_count) FROM service_watermark WHERE service = 'wallet' AND floor_epoch = 1"))
                .isEqualTo("60 60 1");
        assertThat(counter("wallet")).isEqualTo(1);
        assertThat(active("wallet")).isEqualTo(1);
        // The floor is not lowered, and no incident was started.
        assertThat(control.value("SELECT max_seen FROM service_watermark WHERE service = 'wallet'"))
                .isEqualTo("100");
        assertThat(driver.phase()).isEqualTo("OPEN");
        assertThat(control.value("SELECT epoch FROM control_head")).isEqualTo("1");
        assertThat(control.value("SELECT count(*) FROM recovery_incident")).isEqualTo("1");
        // Only that service, and only its own series.
        assertThat(driver.leased("ledger", 1, "OPEN", 5).epoch()).isEqualTo(1);
        assertThat(active("ledger")).isZero();
        assertThat(counter("ledger")).isZero();
    }

    @Test
    void theControlLogCannotBeFlooded() {
        refused("wallet", 1, 60);
        // The same report again, and a restored counter that moves with every request.
        refused("wallet", 1, 60);
        for (long reported = 61; reported < 90; reported++) {
            refused("wallet", 1, reported);
        }

        assertThat(entries()).isEqualTo(1);
        assertThat(counter("wallet")).isEqualTo(31);
        assertThat(control.value("SELECT concat(regression_first_reported, ' ', regression_latest_reported, ' ',"
                        + " regression_count) FROM service_watermark WHERE service = 'wallet' AND floor_epoch = 1"))
                .isEqualTo("60 89 31");

        // One more entry for the next interval, and not before.
        control.clock.advance(WatermarkRegression.LOG_INTERVAL.minusSeconds(60));
        refused("wallet", 1, 90);
        assertThat(entries()).isEqualTo(1);
        control.clock.advance(Duration.ofSeconds(61));
        refused("wallet", 1, 91);
        assertThat(entries()).isEqualTo(2);
        refused("wallet", 1, 92);
        assertThat(entries()).isEqualTo(2);
    }

    @Test
    void theRegressionPersistsWhenTheRestoredCounterCatchesUpAndAcrossARestart() {
        refused("wallet", 1, 60);

        // The restored counter passes the old floor: the service stays refused, because the regression stands.
        refused("wallet", 1, 100);
        refused("wallet", 1, 5_000);
        driver.lease("wallet", RecoveryDriver.challenge(), 1, "FENCED", 1).refused(409, CODE);

        control.restart();
        refused("wallet", 1, 5_001);
        assertThat(active("wallet")).isEqualTo(1);
        assertThat(control.value("SELECT regression_count FROM service_watermark WHERE service = 'wallet'"
                        + " AND floor_epoch = 1"))
                .isEqualTo("5");
    }

    @Test
    void aNewEpochStartsCleanBecauseItsFloorIsItsOwn() {
        refused("wallet", 1, 60);

        RecoveryDriver next = new RecoveryDriver(control);
        next.toOpen();

        // A restore was declared and the epoch moved: the counter may be anywhere and the regression of epoch 1 is
        // history. Its row and its log entry stay.
        assertThat(next.leased("wallet", 2, "OPEN", 40).watermarkFloor()).isEqualTo(40);
        assertThat(active("wallet")).isZero();
        assertThat(control.rows("SELECT concat(floor_epoch, ' ', regression_count) FROM service_watermark"
                        + " WHERE service = 'wallet' ORDER BY floor_epoch"))
                .containsExactly("1 1", "2 0");
        assertThat(entries()).isEqualTo(1);
        // And it can be refused again in its own epoch.
        next.lease("wallet", RecoveryDriver.challenge(), 2, "OPEN", 39).refused(409, CODE);
    }

    @Test
    void anEarlierEpochIsNotARegressionBecauseAdmissionRefusesItAlready() {
        // Case 1: a gate that is still in epoch 0 reports a low watermark. It counts for no floor and is no
        // regression; the lease states epoch 1, which the gate follows, and a gate that is behind admits nothing.
        LeaseStatement lease = driver.leased("wallet", 0, "OPEN", 1);

        assertThat(lease.epoch()).isEqualTo(1);
        assertThat(lease.watermarkFloor()).isEqualTo(100);
        assertThat(entries()).isZero();
        assertThat(active("wallet")).isZero();
        // Nor is a gate of the current epoch that is not open: it raises no floor and is compared with none.
        driver.leased("wallet", 1, "FENCED", 1);
        assertThat(entries()).isZero();
    }

    @Test
    void anUndeclaredRestoreWithinTheLastLeaseIntervalIsNotDetected() {
        // Case 3, the documented limit. The service asked last with 100 and its database is then restored from a
        // dump that was taken after that request, within the last lease interval. Its counter is at or above the
        // floor, so nothing is below anything that the control plane has signed. This test states a limit that
        // ADR-023 would address with a trust anchor; it does not describe a guarantee.
        assertThat(driver.leased("wallet", 1, "OPEN", 101).watermarkFloor()).isEqualTo(101);
        assertThat(driver.leased("wallet", 1, "OPEN", 101).watermarkFloor()).isEqualTo(101);

        assertThat(entries()).isZero();
        assertThat(active("wallet")).isZero();
        assertThat(control.value("SELECT regression_count FROM service_watermark WHERE service = 'wallet'"
                        + " AND floor_epoch = 1"))
                .isEqualTo("0");
    }

    @Test
    void theDatabaseNeverClearsOrRewritesARegression() {
        refused("wallet", 1, 60);

        for (String change : new String[] {
            "regression_count = 0",
            "regression_first_reported = 1",
            "regression_first_at = now() + interval '1 day'",
            "regression_logged_at = NULL",
            "regression_logged_at = regression_logged_at - interval '1 day'"
        }) {
            assertThatThrownBy(() -> control.execute(
                            "control_app",
                            "UPDATE service_watermark SET " + change + " WHERE service = 'wallet' AND floor_epoch = 1"))
                    .as(change)
                    .hasStackTraceContaining("a watermark regression is never cleared within its epoch");
        }
    }

    private static final String ROW = " WHERE service = 'wallet' AND floor_epoch = 1";

    @Test
    void noRoleAndNoCodePathCanLowerOrClearARegressionWithinItsEpochAndOnlyAnotherEpochIsClean() {
        refused("wallet", 1, 60);
        refused("wallet", 1, 70);
        String before = control.value("SELECT concat_ws(' ', regression_count, regression_first_reported,"
                + " regression_first_at, regression_logged_at) FROM service_watermark" + ROW);

        // The runtime role and the owner role: every way of clearing, lowering or rewriting the history is refused by
        // the trigger of the table, which binds the owner too (only one who disables the trigger could, which is a
        // change of the schema, and an event of the cluster that this control plane does not see).
        List<String> changes = List.of(
                "regression_count = 0",
                "regression_count = regression_count - 1",
                "regression_first_reported = regression_first_reported + 1",
                "regression_first_at = NULL",
                "regression_first_at = now() + interval '1 day'",
                "regression_logged_at = NULL",
                "regression_logged_at = regression_logged_at - interval '1 minute'",
                "regression_count = 0, regression_first_reported = NULL, regression_latest_reported = NULL,"
                        + " regression_first_at = NULL, regression_logged_at = NULL");
        for (String role : List.of("control_app", "control_owner")) {
            for (String change : changes) {
                assertThatThrownBy(() -> control.execute(role, "UPDATE service_watermark SET " + change + ROW))
                        .as("%s: %s", role, change)
                        .hasStackTraceContaining("a watermark regression is never cleared within its epoch");
            }
            // An upsert is an update of the row, and is bound the same way.
            assertThatThrownBy(() -> control.execute(
                            role,
                            "INSERT INTO service_watermark (service, max_seen, floor_epoch, last_seen)"
                                    + " VALUES ('wallet', 100, 1, now()) ON CONFLICT (service, floor_epoch)"
                                    + " DO UPDATE SET regression_count = 0, regression_first_reported = NULL,"
                                    + " regression_latest_reported = NULL, regression_first_at = NULL,"
                                    + " regression_logged_at = NULL"))
                    .as("%s upsert", role)
                    .hasStackTraceContaining("a watermark regression is never cleared within its epoch");
        }
        assertThatThrownBy(() -> control.execute("control_app", "DELETE FROM service_watermark" + ROW))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> control.execute("control_owner", "DELETE FROM service_watermark" + ROW))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> control.execute("control_app", "TRUNCATE service_watermark"))
                .hasStackTraceContaining("permission denied");
        // The runtime role has no grant on the columns that would let it change the epoch or the floor either.
        assertThatThrownBy(() -> control.execute("control_app", "UPDATE service_watermark SET floor_epoch = 2" + ROW))
                .hasStackTraceContaining("permission denied");
        assertThat(control.value("SELECT concat_ws(' ', regression_count, regression_first_reported,"
                        + " regression_first_at, regression_logged_at) FROM service_watermark" + ROW))
                .isEqualTo(before);

        // No code path: the port that the application uses can only observe a report and count one more refused
        // request. It has no operation that clears, lowers or deletes, and no route of the service reaches the table.
        assertThat(java.util.Arrays.stream(com.ebenyra.recoverycontrol.application.port.Watermarks.class.getMethods())
                        .map(java.lang.reflect.Method::getName)
                        .toList())
                .containsExactlyInAnyOrder("observe", "floor", "seenSince", "regression", "keepRegression");
        var mappings = control.bean(
                        org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class)
                .getHandlerMethods()
                .keySet();
        assertThat(mappings)
                .flatExtracting(info -> info.getMethodsCondition().getMethods())
                .containsOnly(
                        org.springframework.web.bind.annotation.RequestMethod.GET,
                        org.springframework.web.bind.annotation.RequestMethod.POST);
        assertThat(mappings)
                .flatExtracting(info -> info.getPathPatternsCondition().getPatternValues())
                .noneMatch(path -> path.contains("watermark") || path.contains("regression"));

        // Reports that come later, from any value, only count: the history is what it was and grew.
        refused("wallet", 1, 5_000);
        assertThat(control.value(
                        "SELECT regression_count || ' ' || regression_first_reported FROM service_watermark" + ROW))
                .isEqualTo("3 60");

        // Only a subsequent governed epoch has a clean row: it is another row, reached through a new incident.
        RecoveryDriver next = new RecoveryDriver(control);
        next.toOpen();
        assertThat(next.leased("wallet", 2, "OPEN", 40).watermarkFloor()).isEqualTo(40);
        assertThat(control.rows("SELECT concat_ws(' ', floor_epoch, regression_count, regression_first_reported)"
                        + " FROM service_watermark WHERE service = 'wallet' ORDER BY floor_epoch"))
                .containsExactly("1 3 60", "2 0");
    }
}
