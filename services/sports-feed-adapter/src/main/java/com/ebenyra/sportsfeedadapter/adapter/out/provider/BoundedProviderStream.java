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
            try {
                messages.add(json.readValue(text, ProviderMessage.class));
            } catch (JacksonException malformed) {
                if (messages.isEmpty()) {
                    throw new Problem(
                            ErrorKind.UNAVAILABLE, "PROVIDER_MALFORMED", "The provider sent no contract", true);
                }
                break;
            }
            if (messages.size() == MAX_MESSAGES) {
                break;
            }
        }
        return messages;
    }

    static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "PROVIDER_UNAVAILABLE", "The provider gave no usable answer", true);
    }
}
