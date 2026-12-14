package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.wallet.domain.core.events.WalletEvent;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseApproval;
import java.util.Optional;

/** A freeze or a release. It changes no balance. Only {@link Wallet} creates one. */
public final class StatusChange {

    private final Wallet after;
    private final ReleaseApproval approval;
    private final WalletEvent event;

    StatusChange(Wallet after, ReleaseApproval approval, WalletEvent event) {
        this.after = after;
        this.approval = approval;
        this.event = event;
    }

    public Wallet after() {
        return after;
    }

    /** Present on a release. It must be on record before the wallet stops being frozen. */
    public Optional<ReleaseApproval> approval() {
        return Optional.ofNullable(approval);
    }

    public WalletEvent event() {
        return event;
    }
}
