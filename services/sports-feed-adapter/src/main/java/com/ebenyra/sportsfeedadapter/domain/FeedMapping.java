package com.ebenyra.sportsfeedadapter.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One version of what a provider's market means here: the pinned market definition and the key of each external
 * selection. Nothing is matched by name, and an old receipt keeps the version it was read with.
 *
 * @param selections selection key by external selection identifier
 */
public record FeedMapping(
        String providerId,
        String streamId,
        String externalEventId,
        String externalMarketId,
        int version,
        UUID marketId,
        int marketRevision,
        UUID eventId,
        int eventRevision,
        Map<String, String> selections,
        Boolean followsLine,
        Boolean retired) {

    /** A retired version ends the mapping: the provider market is taken no longer and no snapshot states it. */
    public FeedMapping retiredAs(int next) {
        return new FeedMapping(
                providerId,
                streamId,
                externalEventId,
                externalMarketId,
                next,
                marketId,
                marketRevision,
                eventId,
                eventRevision,
                selections,
                followsLine,
                true);
    }

    public boolean ended() {
        return Boolean.TRUE.equals(retired);
    }

    /**
     * Whether the market is an anchor: the provider's main line moves, and each message says where it is. The mapped
     * selections are those of every line.
     */
    public boolean following() {
        return Boolean.TRUE.equals(followsLine);
    }

    public record MappedSelection(String key, String odds) {}

    public FeedMapping {
        selections = Map.copyOf(selections);
    }

    /** The complete defined market, each selection once. */
    public void requireComplete(Set<String> marketKeys) {
        if (selections.size() != marketKeys.size() || !marketKeys.equals(Set.copyOf(selections.values()))) {
            throw Problem.invalid("INCOMPLETE_MAPPING", "A mapping names every selection of the market exactly once");
        }
    }

    /** Refused unless the proposal states exactly the mapped selections: there is no partial patch. */
    public List<MappedSelection> map(Proposal proposal) {
        Map<String, String> odds = new LinkedHashMap<>();
        proposal.selections().forEach(selection -> odds.put(selection.externalSelectionId(), selection.odds()));
        if (!odds.keySet().equals(selections.keySet())) {
            throw Problem.conflict("INCOMPLETE_PROPOSAL", "A proposal states every mapped selection and no other");
        }
        return odds.entrySet().stream()
                .map(entry -> new MappedSelection(selections.get(entry.getKey()), entry.getValue()))
                .toList();
    }
}
