package com.ebenyra.ledger.application.port;

import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.platform.core.Scope;
import java.util.Optional;
import java.util.UUID;

/** The journals of the ledger. They are only ever added. */
public interface JournalRepository {

    /** The journal that a posting key created, with the hash of the command that created it. */
    record Posting(UUID journalId, String payloadHash) {}

    /**
     * Adds a journal with its lines. False, with nothing written, when a uniqueness guarantee refused
     * it: the posting key, one journal per operation, or one reversal per journal.
     */
    boolean add(Scope scope, Journal journal, String postingKey, String payloadHash);

    Optional<Journal> find(Scope scope, UUID journalId);

    Optional<Posting> findPosting(Scope scope, String postingKey);
}
