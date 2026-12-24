package com.ebenyra.marketcatalog.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.MarketState;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.core.valueobjects.Specifier;
import java.util.List;
import java.util.UUID;

/**
 * A concrete market at one revision. Its identity is tenant, event, market type, period and canonical specifiers;
 * the pinned revisions say what it meant when it was made.
 */
public record Market(
        UUID id,
        UUID tenantId,
        UUID eventId,
        int eventRevision,
        UUID typeId,
        int typeRevision,
        UUID templateId,
        int templateRevision,
        UUID sportId,
        int sportRevision,
        String periodCode,
        List<Specifier> specifiers,
        String specifierKey,
        String ruleContractId,
        int ruleContractVersion,
        List<SelectionOption> selections,
        MarketState state,
        int revision) {

    public Market {
        specifiers = List.copyOf(specifiers);
        selections = List.copyOf(selections);
    }

    public Market withSelections(List<SelectionOption> options) {
        requireDraft();
        return next(options, MarketState.DRAFT);
    }

    public Market defined() {
        requireDraft();
        return next(selections, MarketState.DEFINED);
    }

    public Market archived() {
        if (state == MarketState.ARCHIVED) {
            throw Problem.conflict("ARCHIVED", "The market is archived");
        }
        return next(selections, MarketState.ARCHIVED);
    }

    private void requireDraft() {
        if (state != MarketState.DRAFT) {
            throw Problem.conflict("NOT_DRAFT", "A " + state + " market keeps its meaning");
        }
    }

    private Market next(List<SelectionOption> options, MarketState target) {
        return new Market(
                id,
                tenantId,
                eventId,
                eventRevision,
                typeId,
                typeRevision,
                templateId,
                templateRevision,
                sportId,
                sportRevision,
                periodCode,
                specifiers,
                specifierKey,
                ruleContractId,
                ruleContractVersion,
                options,
                target,
                revision + 1);
    }
}
