package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.saga.BoundRecoveryWrite;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/** The gate must inspect the writer and refuse the old transaction pattern, not just the absence of an import. */
class RecoveryBindingRuleTest {

    private static final String ROOT = "com.ebenyra.architecture";

    static final class CompliantWriter {

        boolean write(UnitOfWork transaction, Quarantines records, Quarantine row) {
            return BoundRecoveryWrite.admitted(
                    transaction, AdmissionMode.QUARANTINE, row.incidentId(), row.epoch(), () -> records.add(row));
        }
    }

    static final class StaleEpochWriter {

        boolean write(UnitOfWork transaction, Quarantines records, Quarantine row) {
            return transaction.admittedCall(AdmissionMode.QUARANTINE, () -> records.add(row));
        }
    }

    static final class BypassingWriter {

        boolean write(UnitOfWork transaction, Quarantines records, Quarantine row) {
            // Merely calling the boundary elsewhere must not permit a direct writing entry point.
            BoundRecoveryWrite.admitted(
                    transaction, AdmissionMode.QUARANTINE, row.incidentId(), row.epoch(), () -> true);
            return transaction.admittedWith(AdmissionMode.QUARANTINE, context -> records.add(row));
        }
    }

    @Test
    void aWriterThroughTheBoundBoundaryIsSelectedAndAccepted() {
        var fixture = new ClassFileImporter().importClasses(CompliantWriter.class);
        assertThat(fixture.stream().filter(type -> ArchitectureRules.writesRecoveryRecords(type, ROOT)))
                .hasSize(1);
        ArchitectureRules.recoveryRecordsUseBoundAdmission(ROOT).check(fixture);
    }

    @Test
    void theOldWritingEntryPointsAndABoundaryCallUsedAsACoverAreRefused() {
        var fixtures = new ClassFileImporter().importClasses(StaleEpochWriter.class, BypassingWriter.class);
        var result = ArchitectureRules.recoveryRecordsUseBoundAdmission(ROOT).evaluate(fixtures);

        assertThat(result.getFailureReport().getDetails())
                .anyMatch(detail -> detail.contains("StaleEpochWriter") && detail.contains("admittedCall"))
                .anyMatch(
                        detail -> detail.contains("StaleEpochWriter") && detail.contains("no bound recovery admission"))
                .anyMatch(detail -> detail.contains("BypassingWriter") && detail.contains("admittedWith"));
    }
}
