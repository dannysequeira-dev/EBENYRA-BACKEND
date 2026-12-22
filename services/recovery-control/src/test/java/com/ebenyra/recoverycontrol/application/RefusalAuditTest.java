package com.ebenyra.recoverycontrol.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.domain.LogPosition;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class RefusalAuditTest {

    private static final class Recording implements ControlLog {

        final List<String> entries = new ArrayList<>();
        boolean failing;

        @Override
        public long enter(String kind, byte[] body, String actor) {
            if (failing) {
                throw new IllegalStateException("log unavailable");
            }
            entries.add(kind + " " + actor + " " + new String(body, StandardCharsets.UTF_8));
            return entries.size();
        }

        @Override
        public LogPosition latest() {
            return new LogPosition(entries.size(), "0".repeat(64));
        }

        @Override
        public java.util.Optional<String> digestAt(long sequence) {
            return java.util.Optional.empty();
        }
    }

    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            return work.apply(new AdmittedContext(0, "-", "OPEN"));
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aRefusalIsRecordedWithItsCode() {
        Recording log = new Recording();

        assertThatThrownBy(() -> new RefusalAudit(log, DIRECT).audited("X_REFUSED", "t", "-", "actor", () -> {
                    throw Problem.conflict("SOME_CODE", "no");
                }))
                .isInstanceOf(Problem.class);

        assertThat(log.entries).singleElement().asString().contains("code=SOME_CODE");
    }

    @Test
    void anUnexpectedFailureIsRecordedWithAGenericCodeAndNothingElse() {
        Recording log = new Recording();
        IllegalStateException failure = new IllegalStateException("secret detail of the failure");

        assertThatThrownBy(() -> new RefusalAudit(log, DIRECT).audited("X_REFUSED", "t", "-", "actor", () -> {
                    throw failure;
                }))
                .isSameAs(failure);

        assertThat(log.entries)
                .singleElement()
                .asString()
                .contains("code=UNEXPECTED_FAILURE")
                .doesNotContain("secret");
    }

    @Test
    void aLogThatCannotBeWrittenDoesNotHideTheFailure() {
        Recording log = new Recording();
        log.failing = true;
        IllegalStateException failure = new IllegalStateException("original");

        assertThatThrownBy(() -> new RefusalAudit(log, DIRECT).audited("X_REFUSED", "t", "-", "actor", () -> {
                    throw failure;
                }))
                .isSameAs(failure);

        assertThat(failure.getSuppressed()).hasSize(1);
    }
}
