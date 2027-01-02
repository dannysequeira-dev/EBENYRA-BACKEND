package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Canonical;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The reads of other workloads: the chained directory (F012-06) and the publication fences (F012-02). */
public class DirectoryService {

    public static final int PAGE = 100;
    public static final int MAX_FENCES = 100;

    public record Change(long position, String recordType, UUID recordId, Map<String, String> record, String digest) {
        public Change {
            record = Map.copyOf(record);
        }
    }

    public record Page(
            long epoch,
            List<Change> changes,
            long nextAfter,
            long watermark,
            String afterDigest,
            String watermarkDigest) {
        public Page {
            changes = List.copyOf(changes);
        }
    }

    public record Link(long epoch, long number, String digest) {}

    public record Fence(UUID tenantId, UUID bookId, long version, String state) {}

    public record Fences(long securityEpoch, List<Fence> fences) {
        public Fences {
            fences = List.copyOf(fences);
        }
    }

    private final Commands commands;
    private final Journal journal;
    private final Records records;
    private final TransactionContext context;
    private final IdentityWitness witness;

    public DirectoryService(
            Commands commands, Journal journal, Records records, TransactionContext context, IdentityWitness witness) {
        this.witness = witness;
        this.commands = commands;
        this.journal = journal;
        this.records = records;
        this.context = context;
    }

    public Page page(Principal actor, Long epoch, long after, Long until) {
        actor.require("tenancy:directory.read");
        if (after < 0 || (until != null && until < 0) || (after > 0 && epoch == null)) {
            throw Problem.invalid("INVALID_REQUEST", "The position is not valid");
        }
        return commands.read(null, () -> {
            IdentityWitnessService.requireNoAlarm(witness);
            Journal.Head head = journal.head();
            requireEpoch(epoch, head);
            long watermark = until == null ? head.position() : Math.min(until, head.position());
            List<Change> changes = journal.entries(head.epoch(), after, watermark, PAGE).stream()
                    .map(entry -> new Change(
                            entry.position(), entry.recordType(), entry.recordId(), entry.record(), entry.digest()))
                    .toList();
            return new Page(
                    head.epoch(),
                    changes,
                    changes.isEmpty() ? after : changes.getLast().position(),
                    watermark,
                    digestAt(head.epoch(), after),
                    digestAt(head.epoch(), watermark));
        });
    }

    public Link chain(Principal actor, long epoch, long number) {
        actor.require("tenancy:directory.read");
        return commands.read(null, () -> {
            IdentityWitnessService.requireNoAlarm(witness);
            requireEpoch(epoch, journal.head());
            String digest = number < 0 ? null : digestAt(epoch, number);
            if (digest == null) {
                throw new Problem(ErrorKind.NOT_FOUND, "UNKNOWN_NUMBER", "The directory has no such number", false);
            }
            return new Link(epoch, number, digest);
        });
    }

    public Change book(Principal actor, UUID bookId) {
        actor.require("tenancy:directory.read");
        return commands.read(null, () -> {
            IdentityWitnessService.requireNoAlarm(witness);
            return journal.latest(journal.head().epoch(), DirectoryWriter.BOOK, bookId)
                    .map(entry -> new Change(
                            entry.position(), entry.recordType(), entry.recordId(), entry.record(), entry.digest()))
                    .orElseThrow(Problem::notFound);
        });
    }

    /** Only books that the caller names and covers; an unknown one is left out, which S14 treats as unconfirmed. */
    public Fences fences(Principal actor, List<Scope> books) {
        actor.require("tenancy:fence.read");
        if (books.isEmpty() || books.size() > MAX_FENCES) {
            throw Problem.invalid("INVALID_REQUEST", "Between 1 and 100 books must be named");
        }
        books.forEach(book -> actor.requireBook(book.tenantId(), book.bookId()));
        return commands.read(null, () -> {
            long epoch = context.epochs().security();
            return new Fences(
                    epoch,
                    books.stream()
                            .flatMap(book -> records.fence(book.tenantId(), book.bookId()).stream())
                            .map(fence -> new Fence(fence.tenantId(), fence.bookId(), fence.version(), fence.state()))
                            .toList());
        });
    }

    private String digestAt(long epoch, long position) {
        return position == 0
                ? Canonical.origin(epoch)
                : journal.digestAt(epoch, position).orElse(null);
    }

    private static void requireEpoch(Long epoch, Journal.Head head) {
        if (epoch != null && epoch != head.epoch()) {
            throw Problem.conflict("POSITION_EXPIRED", "The position is of another epoch; start at 0");
        }
    }
}
