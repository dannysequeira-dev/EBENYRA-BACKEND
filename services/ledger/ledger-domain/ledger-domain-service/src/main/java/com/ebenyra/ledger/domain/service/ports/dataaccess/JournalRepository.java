package com.ebenyra.ledger.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.valueobjects.IntentClaim;
import java.util.Optional;
import java.util.UUID;

/** The journals of the ledger. They are only ever added. */
public interface JournalRepository {

    /** The journal that a posting key created, with the hash of the command that created it. */
    record Posting(UUID journalId, String payloadHash) {}

    /**
     * The identity under which a posting key was recorded.
     *
     * @param intentHash absent for a journal older than intent fingerprints
     */
    record RecordedPosting(UUID journalId, UUID operationId, String intentHash) {}

    /** @param intentHash absent for a journal older than intent fingerprints */
    record RecordedIntent(UUID journalId, String intentHash) {}

    /**
     * Adds a journal with its lines. False, with nothing written, when a uniqueness guarantee refused
     * it: the posting key, one journal per operation, or one reversal per journal.
     */
    boolean add(Scope scope, Journal journal, String postingKey, String payloadHash, IntentClaim claim);

    /** The recorded intent of the journal of an operation; empty when the operation has none. */
    Optional<RecordedIntent> findIntent(Scope scope, UUID operationId);

    Optional<Journal> find(Scope scope, UUID journalId);

    Optional<Posting> findPosting(Scope scope, String postingKey);

    /** The identity of the journal that a posting key created. Reads only. */
    Optional<RecordedPosting> findRecordedPosting(Scope scope, String postingKey);
}
