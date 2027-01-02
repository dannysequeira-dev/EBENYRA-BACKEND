package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.List;

/** The owner of the usable state of books. A failure is thrown; only an answer confirms anything. */
public interface FenceSource {

    int MAX_BOOKS = 50;

    record Stated(Scope scope, long version, boolean open) {}

    record Answer(long securityEpoch, List<Stated> fences) {
        public Answer {
            fences = List.copyOf(fences);
        }
    }

    /** At most {@link #MAX_BOOKS} books, which keeps a page within the header limit of the owner; one that the owner does not know is left out. */
    Answer pull(List<Scope> books);
}
