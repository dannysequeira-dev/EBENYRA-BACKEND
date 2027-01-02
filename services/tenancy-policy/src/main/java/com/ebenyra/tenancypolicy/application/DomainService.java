package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.HostProof;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.DomainBinding;
import com.ebenyra.tenancypolicy.domain.DomainProof;
import com.ebenyra.tenancypolicy.domain.DomainState;
import com.ebenyra.tenancypolicy.domain.HostName;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Host bindings: one live binding for a host, proof of control, periodic recheck and release. */
public class DomainService {

    private static final Logger LOG = LoggerFactory.getLogger(DomainService.class);
    private static final String DOMAIN = "DOMAIN";
    private static final int RECHECK_BATCH = 100;

    private final Commands commands;
    private final UnitOfWork transaction;
    private final EpochService epochs;
    private final Organization organization;
    private final Records records;
    private final TransactionContext context;
    private final DirectoryWriter directory;
    private final ChangeLedger changes;
    private final Facts facts;
    private final Journal journal;
    private final HostProof proof;
    private final List<String> reservedSuffixes;

    public DomainService(
            Commands commands,
            UnitOfWork transaction,
            EpochService epochs,
            Organization organization,
            Records records,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            Journal journal,
            HostProof proof,
            List<String> reservedSuffixes) {
        this.commands = commands;
        this.transaction = transaction;
        this.epochs = epochs;
        this.organization = organization;
        this.records = records;
        this.context = context;
        this.directory = directory;
        this.changes = changes;
        this.facts = facts;
        this.journal = journal;
        this.proof = proof;
        this.reservedSuffixes = List.copyOf(reservedSuffixes);
    }

    /** @param brandId null for the portal of the tenant */
    public Answer bind(Command command, UUID tenantId, UUID id, String asciiHost, UUID brandId) {
        authorize(command.actor(), tenantId);
        String host = HostName.normalize(asciiHost, reservedSuffixes);
        return commands.run(command, tenantId, List.of("domain.bind", tenantId, id, host, "" + brandId), () -> {
            organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
            if (brandId != null) {
                organization.brand(tenantId, brandId).orElseThrow(Problem::notFound);
            }
            // A host of another tenant has to be seen, so the question is asked over every tenant.
            context.platform();
            boolean held = records.hostHeld(host, tenantId, context.now().minus(DomainProof.COOLING), true);
            context.tenant(tenantId);
            if (held) {
                throw Problem.conflict("DOMAIN_IN_USE", "The host is not available");
            }
            String challenge = "ebenyra-verification=" + UUID.randomUUID();
            organization.add(new DomainBinding(
                    tenantId, id, host, brandId, DomainState.PENDING_PROOF, challenge, 1, null, null, null, null));
            facts.record(command, "DomainBindingChanged", DOMAIN, id, 1, tenantId, "state", DomainState.PENDING_PROOF);
            directory.domain(tenantId, id);
            return Answer.done(
                    "domainId", id, "host", host, "state", DomainState.PENDING_PROOF, "challenge", challenge);
        });
    }

    /** Looks the challenge up, outside any transaction, and applies what was found. */
    public Answer prove(Command command, UUID tenantId, UUID id) {
        authorize(command.actor(), tenantId);
        DomainBinding seen =
                commands.read(tenantId, () -> organization.domain(tenantId, id)).orElseThrow(Problem::notFound);
        DomainProof.Lookup lookup = proof.lookup(seen.host(), seen.challenge());
        if (lookup == DomainProof.Lookup.OUTAGE) {
            throw new Problem(ErrorKind.UNAVAILABLE, "PROOF_UNAVAILABLE", "No proof can be read now", true);
        }
        return commands.run(command, tenantId, List.of("domain.proof", tenantId, id), () -> {
            DomainBinding binding = organization.lockDomain(tenantId, id).orElseThrow(Problem::notFound);
            Instant now = context.now();
            if (records.claimExpired(binding.id(), now.minus(DomainProof.CLAIM_LIFE))) {
                throw Problem.conflict("CLAIM_EXPIRED", "The claim has expired; bind the host again");
            }
            DomainBinding next = DomainProof.after(binding, lookup, now);
            if (next.state() == DomainState.VERIFIED && binding.state() != DomainState.VERIFIED) {
                context.platform();
                boolean held = records.hostHeld(next.host(), tenantId, now.minus(DomainProof.COOLING), false);
                context.tenant(tenantId);
                if (held) {
                    throw Problem.conflict("DOMAIN_IN_USE", "The host is not available");
                }
            }
            apply(command, binding, next);
            return Answer.done("domainId", id, "host", next.host(), "state", next.state());
        });
    }

    public Answer requestRelease(Command command, UUID tenantId, UUID id) {
        authorize(command.actor(), tenantId);
        return commands.run(command, tenantId, List.of("domain.release", tenantId, id), () -> {
            DomainBinding binding = organization.lockDomain(tenantId, id).orElseThrow(Problem::notFound);
            requireLive(binding);
            return changes.open(
                    command, ChangeAction.DOMAIN_RELEASE, tenantId, null, "domainId", id, "host", binding.host());
        });
    }

    Answer applyRelease(Command command, ChangeRequest change) {
        UUID tenantId = change.tenantId();
        UUID id = UUID.fromString(change.content().get("domainId"));
        DomainBinding binding = organization.lockDomain(tenantId, id).orElseThrow(Problem::notFound);
        requireLive(binding);
        DomainBinding next = binding.released(context.now());
        apply(command, binding, next);
        return Answer.done("domainId", id, "host", next.host(), "state", next.state());
    }

    /**
     * One bounded pass over the verified and failing hosts that are due and over the claims that have expired. A
     * binding that fails is left for the next pass and does not stop the others.
     */
    public void recheck() {
        epochs.requireOpen();
        List<Records.Owned> due = transaction.snapshot(() -> {
            context.platform();
            Instant now = context.now();
            return records.domainsDue(now.minus(DomainProof.RECHECK), now.minus(DomainProof.CLAIM_LIFE), RECHECK_BATCH);
        });
        for (Records.Owned owned : due) {
            try {
                recheck(owned);
            } catch (StartOver again) {
                // A new security epoch: the next pass opens it first.
                return;
            } catch (RuntimeException failed) {
                LOG.warn(
                        "A host binding could not be rechecked: {}",
                        failed.getClass().getSimpleName());
            }
        }
    }

    private void recheck(Records.Owned owned) {
        DomainBinding seen = commands.read(owned.tenantId(), () -> organization.domain(owned.tenantId(), owned.id()))
                .orElseThrow();
        boolean claim = seen.state() == DomainState.PENDING_PROOF;
        DomainProof.Lookup lookup = claim ? null : proof.lookup(seen.host(), seen.challenge());
        transaction.run(() -> {
            context.tenant(owned.tenantId());
            epochs.admit();
            DomainBinding binding =
                    organization.lockDomain(owned.tenantId(), owned.id()).orElseThrow();
            DomainBinding next;
            if (binding.state() == DomainState.RELEASED) {
                return;
            } else if (claim) {
                Instant now = context.now();
                if (!records.claimExpired(binding.id(), now.minus(DomainProof.CLAIM_LIFE))) {
                    return;
                }
                next = binding.released(now);
            } else {
                next = DomainProof.after(binding, lookup, context.now());
            }
            organization.save(next);
            if (next.state() != binding.state()) {
                journal.fact(
                        new Journal.Fact(
                                "DomainBindingChanged",
                                DOMAIN,
                                next.id(),
                                next.version(),
                                next.tenantId(),
                                Answer.map("state", next.state())),
                        "system:domain-recheck",
                        "recheck");
                directory.domain(owned.tenantId(), owned.id());
            }
        });
    }

    private void apply(Command command, DomainBinding before, DomainBinding next) {
        organization.save(next);
        if (next.state() != before.state()) {
            facts.record(
                    command,
                    "DomainBindingChanged",
                    DOMAIN,
                    next.id(),
                    next.version(),
                    next.tenantId(),
                    "state",
                    next.state());
            directory.domain(next.tenantId(), next.id());
        }
    }

    private static void requireLive(DomainBinding binding) {
        if (binding.state() == DomainState.RELEASED) {
            throw Problem.conflict("INVALID_STATE", "The host is already released");
        }
    }

    private static void authorize(Principal actor, UUID tenantId) {
        actor.require("tenancy:domain.write");
        actor.requireTenant(tenantId);
    }
}
