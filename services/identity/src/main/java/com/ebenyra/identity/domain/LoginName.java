package com.ebenyra.identity.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** The normalized email by which a person signs in. It is never the key of anything across realms. */
public record LoginName(String value) {

    private static final Pattern SHAPE = Pattern.compile("[^\\s@\\p{Cntrl}]{1,64}@[^\\s@\\p{Cntrl}]{1,189}");

    public static LoginName of(String text) {
        String value = text == null
                ? ""
                : Normalizer.normalize(text.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        if (value.length() > 254 || !SHAPE.matcher(value).matches()) {
            throw Problem.invalid("INVALID_EMAIL", "The email address is not valid");
        }
        return new LoginName(value);
    }
}
