package com.ebenyra.ledger.domain.service.ports.input.service;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.service.dto.command.IntentDeclaration;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import java.util.List;
import java.util.UUID;

/** Posts and reverses journals, once per posting key. There is no update or delete use case. */
public interface JournalCommandService {

    JournalView post(
            Scope scope,
            String postingKey,
            UUID operationId,
            CurrencyUnit currency,
            List<PostingLine> lines,
            IntentDeclaration intent,
            boolean reassertion);

    /** The original is read and its mirror written in one transaction. */
    JournalView reverse(
            Scope scope,
            UUID originalId,
            String postingKey,
            UUID operationId,
            IntentDeclaration intent,
            boolean reassertion);
}
