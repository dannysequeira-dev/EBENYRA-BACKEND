package com.ebenyra.sportsfeedadapter.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.application.port.ProviderStream;
import com.ebenyra.sportsfeedadapter.domain.Proposal;
import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import java.util.List;

/**
 * Pulls one stream of one provider into one book. Provider and stream are fixed by configuration: a message that
 * names others is dropped. A refusal stops the batch, and the next pull resumes after the last accepted cursor.
 */
public class PullService {

    /** @param dropped messages that named another provider or stream */
    public record Result(int submitted, int dropped) {}

    private final FeedService feed;
    private final ProviderStream provider;

    public PullService(FeedService feed, ProviderStream provider) {
        this.feed = feed;
        this.provider = provider;
    }

    public Result pull(Scope scope, String providerId, String streamId) {
        String cursor = null;
        try {
            cursor = feed.health(scope, providerId, streamId).cursor();
        } catch (Problem unknown) {
            if (!"NOT_FOUND".equals(unknown.code())) {
                throw unknown;
            }
        }
        List<ProviderMessage> messages;
        try {
            messages = provider.read(cursor);
        } catch (Problem failed) {
            if ("PROVIDER_MALFORMED".equals(failed.code())) {
                feed.unreadable(scope, providerId, streamId);
            }
            throw failed;
        }
        int submitted = 0;
        int dropped = 0;
        for (ProviderMessage message : messages) {
            if (!providerId.equals(message.providerId())
                    || !streamId.equals(message.streamId())
                    || !message.names(scope)) {
                dropped++;
                continue;
            }
            Proposal proposal;
            try {
                proposal = message.proposal();
            } catch (Problem invalid) {
                feed.unreadable(scope, providerId, streamId);
                throw invalid;
            }
            feed.submit(scope, proposal);
            submitted++;
        }
        return new Result(submitted, dropped);
    }
}
