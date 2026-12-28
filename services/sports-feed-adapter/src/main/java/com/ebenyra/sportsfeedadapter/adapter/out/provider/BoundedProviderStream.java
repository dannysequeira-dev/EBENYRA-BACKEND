package com.ebenyra.sportsfeedadapter.adapter.out.provider;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.sportsfeedadapter.application.port.ProviderStream;
import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** What every transport of a pulled stream does with the messages it collected. */
abstract class BoundedProviderStream implements ProviderStream {

    static final int MAX_BYTES = 262_144;
    static final int MAX_MESSAGES = 100;

    private final JsonMapper json;

    BoundedProviderStream(JsonMapper json) {
        this.json = json;
    }

    final JsonMapper json() {
        return json;
    }

    /** The readable messages before an unreadable one are delivered; the next read starts at it and reports it. */
    List<ProviderMessage> batch(List<String> texts) {
        List<ProviderMessage> messages = new ArrayList<>();
        for (String text : texts) {
            ProviderMessage message;
            try {
                message = json.readValue(text, ProviderMessage.class);
            } catch (JacksonException malformed) {
                message = null;
            }
            if (message == null) {
                if (messages.isEmpty()) {
                    throw malformed();
                }
                break;
            }
            messages.add(message);
            if (messages.size() == MAX_MESSAGES) {
                break;
            }
        }
        return messages;
    }

    /** Also for a first message too large to hold: the stream cannot pass it and says so. */
    static Problem malformed() {
        return new Problem(ErrorKind.UNAVAILABLE, "PROVIDER_MALFORMED", "The provider sent no contract", true);
    }

    static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "PROVIDER_UNAVAILABLE", "The provider gave no usable answer", true);
    }
}
