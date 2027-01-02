package com.ebenyra.apigateway.application.port;

import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.RequestedScope;
import java.util.List;
import java.util.UUID;

/** What the gateway asks of S02: a context for one request, and the book behind a host. */
public interface Authority {

    /** @param handle the session handle of the person; it is never written anywhere */
    record Question(
            String handle,
            String host,
            String target,
            List<String> required,
            List<String> optional,
            RequestedScope scope,
            boolean write,
            String operation,
            String operationKey,
            String requestHash) {
        public Question {
            required = List.copyOf(required);
            optional = List.copyOf(optional);
        }

        @Override
        public String toString() {
            return "Question[" + target + " " + required + "]";
        }
    }

    /**
     * @param context the delegated context, or null when S02 refused
     * @param principal who S02 says the person is, for limits only
     * @param refusal the answer of S02 when it refused
     * @param unknownSession S02 knows no session for the handle
     */
    record Answer(String context, String principal, Reply refusal, boolean unknownSession) {
        @Override
        public String toString() {
            return "Answer[" + (refusal == null ? "permitted" : refusal.status()) + "]";
        }
    }

    /** The book that a verified host of a brand belongs to; both null when the host has none. */
    record Host(UUID tenantId, UUID bookId, Reply refusal) {}

    Answer evaluate(Question question);

    Host resolve(String host);
}
