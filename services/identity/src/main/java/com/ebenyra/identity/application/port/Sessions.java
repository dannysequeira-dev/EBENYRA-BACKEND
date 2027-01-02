package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.Assurance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Sessions and the known browsers. Only digests of handles are stored. */
public interface Sessions {

    record Session(
            UUID id,
            UUID subjectId,
            UUID realmId,
            String host,
            UUID domainId,
            Assurance assurance,
            Instant authenticatedAt,
            Instant createdAt,
            Instant lastActivityAt,
            int idleSeconds,
            Instant expiresAt,
            long epoch,
            boolean ended,
            boolean restricted) {}

    void create(Session session, String handleDigest);

    Optional<Session> find(String handleDigest);

    Optional<Session> byId(UUID id);

    /** The live sessions of a subject, oldest first. */
    List<Session> live(UUID subjectId);

    void touch(UUID id, Instant now);

    void rotateHandle(UUID id, String handleDigest);

    /** A new authentication in a live session: its level, its time and no restriction. */
    void reauthenticated(UUID id, Assurance assurance, Instant now);

    /** The same person, shown again: its time only. Level and restriction stay as they are. */
    void confirmedAgain(UUID id, Instant now);

    /** Ends what is past its end and removes what ended before the instant, with expired devices and flows. */
    void purge(Instant now, Instant endedBefore);

    /** True when this call ended it. */
    boolean end(UUID id, String reason, Instant now);

    /** As {@link #end}, only if the session was not used or renewed since it was read. */
    boolean endIfIdleSince(UUID id, Instant lastActivityAt, String reason, Instant now);

    int endAll(UUID subjectId, UUID except, String reason, Instant now);

    /** Every live session of the deployment. */
    int endEverything(String reason, Instant now);

    boolean knownDevice(String digest, UUID subjectId, String host, Instant now);

    /** Keeps the newest {@code keep} of the subject. */
    void rememberDevice(String digest, UUID subjectId, UUID realmId, String host, Instant now, Instant until, int keep);

    void forgetDevice(String digest);

    void forgetDevices(UUID subjectId);

    void forgetEveryDevice();
}
