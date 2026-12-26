package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import java.util.List;

/** An operator's release of blocked consumption: the owner is asked again. */
public class ReconciliationService {

    private final AuthorityService authority;
    private final FeedPosition feed;
    private final UnitOfWork transaction;

    public ReconciliationService(AuthorityService authority, FeedPosition feed, UnitOfWork transaction) {
        this.authority = authority;
        this.feed = feed;
        this.transaction = transaction;
    }

    /** The books with a board: the consumption that is released is that of each of them. */
    public List<Scope> affected() {
        return authority.boardScopes();
    }

    public void release() {
        transaction.run(feed::forget);
    }
}
