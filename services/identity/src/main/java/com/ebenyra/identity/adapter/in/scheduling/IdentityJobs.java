package com.ebenyra.identity.adapter.in.scheduling;

import com.ebenyra.identity.application.Bootstrap;
import com.ebenyra.identity.application.Containment;
import com.ebenyra.identity.application.Directory;
import com.ebenyra.identity.application.EpochGate;
import com.ebenyra.identity.application.Housekeeping;
import com.ebenyra.identity.application.NoticeDispatcher;
import com.ebenyra.identity.application.Restoration;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The background refresh of the directory, the epoch for the metrics and the purge. No label names a person. */
@Component
public class IdentityJobs {

    private static final Logger LOG = LoggerFactory.getLogger(IdentityJobs.class);

    private final Directory directory;
    private final EpochGate epochs;
    private final Housekeeping housekeeping;
    private final NoticeDispatcher notices;
    private final AtomicLong noticeAge = new AtomicLong();
    private final AtomicBoolean sending = new AtomicBoolean();
    private final ExecutorService elsewhere = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("identity-background").daemon().factory());
    private final Bootstrap bootstrap;
    private final Containment containment;
    private final AtomicLong bootstrapUses = new AtomicLong();
    private final AtomicLong containmentRefused = new AtomicLong();
    private final AtomicLong contained = new AtomicLong();
    private final AtomicLong recoveryStatements = new AtomicLong();
    private final Restoration restoration;
    private final AtomicReference<EpochGate.Status> status =
            new AtomicReference<>(new EpochGate.Status(true, -1, 0, false));

    public IdentityJobs(
            Directory directory,
            EpochGate epochs,
            Housekeeping housekeeping,
            NoticeDispatcher notices,
            Bootstrap bootstrap,
            Containment containment,
            Restoration restoration,
            MeterRegistry meters) {
        this.restoration = restoration;
        Gauge.builder("ebenyra.identity.containment.recent", contained, AtomicLong::get)
                .register(meters);
        Gauge.builder("ebenyra.identity.recovery.statements.recent", recoveryStatements, AtomicLong::get)
                .register(meters);
        Gauge.builder(
                        "ebenyra.identity.import.pending",
                        status,
                        value -> value.get().importPending() ? 1 : 0)
                .register(meters);
        this.bootstrap = bootstrap;
        this.containment = containment;
        Gauge.builder("ebenyra.identity.bootstrap.recent", bootstrapUses, AtomicLong::get)
                .register(meters);
        Gauge.builder("ebenyra.identity.containment.refused", containmentRefused, AtomicLong::get)
                .register(meters);
        this.notices = notices;
        Gauge.builder("ebenyra.identity.notices.oldest.seconds", noticeAge, AtomicLong::get)
                .register(meters);
        this.directory = directory;
        this.epochs = epochs;
        this.housekeeping = housekeeping;
        Gauge.builder("ebenyra.identity.closed", status, value -> value.get().closed() ? 1 : 0)
                .register(meters);
        Gauge.builder(
                        "ebenyra.identity.security.epoch",
                        status,
                        value -> value.get().stored())
                .register(meters);
        Gauge.builder(
                        "ebenyra.identity.epoch.floor",
                        status,
                        value -> value.get().floor())
                .register(meters);
        Gauge.builder("ebenyra.identity.directory.age.seconds", directory, Directory::ageSeconds)
                .register(meters);
        Gauge.builder("ebenyra.identity.directory.differs", directory, copy -> copy.differs() ? 1 : 0)
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ebenyra.identity.directory-delay:1s}")
    public void refreshDirectory() {
        directory.refresh();
    }

    @Scheduled(fixedDelayString = "${ebenyra.identity.monitor-delay:5s}")
    public void observe() {
        try {
            status.set(epochs.status());
            bootstrapUses.set(bootstrap.recentUses());
            containmentRefused.set(containment.refusedRecently());
            contained.set(containment.containedRecently());
            recoveryStatements.set(containment.recoveryStatementsRecently());
            noticeAge.set(notices.oldestPending().toSeconds());
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The state of the service could not be read: {}",
                    unavailable.getClass().getSimpleName());
        }
    }

    /** After a new epoch the service stays closed until this succeeds. */
    @Scheduled(
            fixedDelayString = "${ebenyra.identity.import-delay:2s}",
            initialDelayString = "${ebenyra.identity.import-delay:2s}")
    public void importAfterRestore() {
        try {
            restoration.importPending();
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The import after a restore did not complete: {}",
                    unavailable.getClass().getSimpleName());
        }
    }

    /** Mail may hang: notices and the purge never run on the thread that keeps the directory and the epoch fresh. */
    @Scheduled(fixedDelayString = "${ebenyra.identity.notice-delay:1s}")
    public void sendNotices() {
        if (sending.compareAndSet(false, true)) {
            elsewhere.execute(() -> {
                try {
                    notices.dispatch();
                } catch (RuntimeException unavailable) {
                    LOG.warn(
                            "Notices could not be sent: {}",
                            unavailable.getClass().getSimpleName());
                } finally {
                    sending.set(false);
                }
            });
        }
    }

    @Scheduled(fixedDelayString = "${ebenyra.identity.purge-delay:1h}")
    public void purge() {
        elsewhere.execute(() -> {
            try {
                housekeeping.purge();
            } catch (RuntimeException unavailable) {
                LOG.warn("The purge failed: {}", unavailable.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    public void stop() {
        elsewhere.shutdownNow();
    }
}
