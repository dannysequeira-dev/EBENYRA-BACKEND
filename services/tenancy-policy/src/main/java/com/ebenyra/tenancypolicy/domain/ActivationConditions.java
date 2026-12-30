package com.ebenyra.tenancypolicy.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/** What a book needs before it may be activated. Each unmet condition is named. */
public final class ActivationConditions {

    public record Facts(
            boolean tenantActive,
            boolean operatorActive,
            boolean realmAssigned,
            boolean jurisdictionBound,
            List<String> unresolvedKeys,
            boolean productAvailable,
            OptionalInt usableAdministrators,
            List<String> workloadsNotAttested) {
        public Facts {
            unresolvedKeys = List.copyOf(unresolvedKeys);
            workloadsNotAttested = List.copyOf(workloadsNotAttested);
        }
    }

    private ActivationConditions() {}

    public static List<String> unmet(Facts facts) {
        List<String> unmet = new ArrayList<>();
        if (!facts.tenantActive()) {
            unmet.add("TENANT_NOT_ACTIVE");
        }
        if (!facts.operatorActive()) {
            unmet.add("OPERATOR_NOT_ACTIVE");
        }
        if (!facts.realmAssigned()) {
            unmet.add("REALM_MISSING");
        }
        if (!facts.jurisdictionBound()) {
            unmet.add("JURISDICTION_MISSING");
        }
        if (!facts.unresolvedKeys().isEmpty()) {
            unmet.add("POLICY_UNRESOLVED " + String.join(",", facts.unresolvedKeys()));
        }
        if (!facts.productAvailable()) {
            unmet.add("NO_AVAILABLE_PRODUCT");
        }
        if (facts.usableAdministrators().orElse(0) < 2) {
            unmet.add("ADMINISTRATORS_UNCONFIRMED");
        }
        if (!facts.workloadsNotAttested().isEmpty()) {
            unmet.add("SCOPE_ROLLOUT_MISSING " + String.join(",", facts.workloadsNotAttested()));
        }
        return unmet;
    }
}
