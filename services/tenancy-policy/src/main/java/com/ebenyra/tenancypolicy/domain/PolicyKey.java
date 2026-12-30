package com.ebenyra.tenancypolicy.domain;

import static com.ebenyra.tenancypolicy.domain.Combine.ALL_PERMIT;
import static com.ebenyra.tenancypolicy.domain.Combine.ANY_REQUIRES;
import static com.ebenyra.tenancypolicy.domain.Combine.BINDING;
import static com.ebenyra.tenancypolicy.domain.Combine.INTERSECT;
import static com.ebenyra.tenancypolicy.domain.Combine.MAXIMUM;
import static com.ebenyra.tenancypolicy.domain.Combine.MINIMUM;
import static com.ebenyra.tenancypolicy.domain.Combine.NEAREST;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** The key registry. It states keys and how they combine; it states no value. */
public enum PolicyKey {
    SIGN_IN_METHODS("auth.sign-in-methods", ValueType.SET, INTERSECT, true, Level.PLATFORM),
    PLAYER_MFA("auth.player-mfa-required", ValueType.FLAG, ANY_REQUIRES, true, Level.PLATFORM),
    STEP_UP("auth.step-up-required", ValueType.FLAG, ANY_REQUIRES, true, Level.PLATFORM),
    MINIMUM_ASSURANCE("auth.minimum-assurance", ValueType.ASSURANCE, MAXIMUM, true, Level.PLATFORM),
    IDLE_MINUTES("session.max-idle-minutes", ValueType.NUMBER, MINIMUM, true, Level.PLATFORM),
    ABSOLUTE_MINUTES("session.max-absolute-minutes", ValueType.NUMBER, MINIMUM, true, Level.PLATFORM),
    PUBLIC_BROWSING("access.public-browsing", ValueType.FLAG, ALL_PERMIT, true, Level.PLATFORM),
    PLAYER_REGISTRATION("access.player-registration", ValueType.FLAG, ALL_PERMIT, true, Level.PLATFORM),
    SPORTSBOOK("product.sportsbook.available", ValueType.FLAG, ALL_PERMIT, false, null),
    CASINO("product.casino.available", ValueType.FLAG, ALL_PERMIT, false, null),
    LOCALE("presentation.locale", ValueType.TEXT, NEAREST, false, null),
    THEME("presentation.theme", ValueType.TEXT, NEAREST, false, null),
    KYC_POLICY("protection.kyc-policy-ref", ValueType.TEXT, BINDING, true, Level.JURISDICTION),
    PROTECTION_POLICY("protection.protection-policy-ref", ValueType.TEXT, BINDING, true, Level.JURISDICTION);

    /** Stored with every publication: the version of this registry that judged it. */
    public static final int REGISTRY_VERSION = 1;

    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final String key;
    private final ValueType type;
    private final Combine combine;
    private final boolean mandatory;
    private final Level required;

    PolicyKey(String key, ValueType type, Combine combine, boolean mandatory, Level required) {
        this.key = key;
        this.type = type;
        this.combine = combine;
        this.mandatory = mandatory;
        this.required = required;
    }

    public String key() {
        return key;
    }

    public Combine combine() {
        return combine;
    }

    public boolean mandatory() {
        return mandatory;
    }

    /** The level that has to speak before the key can resolve, if the key names one. */
    public Optional<Level> requiredLevel() {
        return Optional.ofNullable(required);
    }

    /** A binding key is set at its one level only; every other key may be stated anywhere. */
    public Set<Level> levels() {
        return combine == BINDING ? EnumSet.of(required) : EnumSet.allOf(Level.class);
    }

    public static PolicyKey of(String key) {
        return Arrays.stream(values())
                .filter(candidate -> candidate.key.equals(key))
                .findFirst()
                .orElseThrow(() -> Problem.invalid("UNKNOWN_POLICY_KEY", "The policy key is not registered"));
    }

    /** The canonical text of a value of this key, or a refusal. */
    public String canonical(String value) {
        if (value == null) {
            throw invalid();
        }
        return switch (type) {
            case SET -> set(value);
            case FLAG -> {
                if (!"true".equals(value) && !"false".equals(value)) {
                    throw invalid();
                }
                yield value;
            }
            case NUMBER -> {
                if (!value.matches("[1-9][0-9]{0,6}")) {
                    throw invalid();
                }
                yield value;
            }
            case ASSURANCE -> {
                if (!value.matches("AAL[123]")) {
                    throw invalid();
                }
                yield value;
            }
            case TEXT -> {
                if (!WORD.matcher(value).matches()) {
                    throw invalid();
                }
                yield value;
            }
        };
    }

    private String set(String value) {
        TreeSet<String> members = new TreeSet<>();
        for (String member : value.split(",", -1)) {
            if (!WORD.matcher(member).matches()) {
                throw invalid();
            }
            members.add(member);
        }
        return String.join(",", members);
    }

    private Problem invalid() {
        return Problem.invalid("INVALID_POLICY_VALUE", "The value of " + key + " is not valid");
    }
}
