package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.util.List;
import java.util.UUID;

/** The authenticated snapshot of the boards that their owner, S14, answers. */
public interface BoardSnapshots {

    /** @param next the event to continue after, null on the last page */
    record Page(List<BoardRow> boards, List<OfferRow> offers, List<MainLine> mainLines, UUID next) {
        public Page {
            boards = List.copyOf(boards);
            offers = List.copyOf(offers);
            mainLines = List.copyOf(mainLines);
        }
    }

    Page page(Scope scope, UUID after);
}
