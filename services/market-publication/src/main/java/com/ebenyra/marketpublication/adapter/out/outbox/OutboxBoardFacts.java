package com.ebenyra.marketpublication.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Nothing relays these facts yet. */
@Component
public class OutboxBoardFacts implements BoardFacts {

    private final OutboxWriter outbox;

    public OutboxBoardFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void changed(Scope scope, UUID eventId, EventBoard board) {
        outbox.append(
                scope,
                "EventBoardChanged",
                "EventBoard",
                DerivedId.of("event-board", scope.tenantId(), scope.bookId(), eventId),
                board.revision(),
                Map.of("eventId", eventId.toString(), "intent", board.intent().name(), "revision", board.revision()));
    }
}
