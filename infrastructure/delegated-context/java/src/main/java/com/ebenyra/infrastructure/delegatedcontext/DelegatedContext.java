package com.ebenyra.infrastructure.delegatedcontext;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The claims of version 1. The signer writes them with {@link #claims()} and a verifier reads them with {@link #read},
 * so both agree on names and shapes. Unknown claims are ignored; an unknown member of the scope is refused.
 */
public record DelegatedContext(
        String audience,
        String presenter,
        PrincipalKind principalKind,
        String subject,
        UUID sessionId,
        AccessClass accessClass,
        Set<String> permissions,
        ContextScope scope,
        UUID accountId,
        String assurance,
        Long authTime,
        UUID decisionId,
        long grantVersion,
        long epoch,
        long issuedAt,
        long expiresAt,
        UUID id,
        RequestBinding binding) {

    /** Request attribute that carries the verified context. */
    public static final String ATTRIBUTE = "ebenyra.delegated-context";

    public static final String HEADER = "Ebenyra-Delegated-Context";
    public static final String TYPE = "ebenyra-context+jwt";
    public static final String ISSUER = "ebenyra-identity";
    public static final int MAX_BYTES = 4096;

    private static final String ANONYMOUS_SUBJECT = "anonymous";
    private static final Pattern PERMISSION = Pattern.compile("[a-z][a-z-]*:[A-Za-z][A-Za-z.:_-]{1,63}");
    private static final Pattern OPERATION = Pattern.compile("[a-z0-9]+([.-][a-z0-9]+){1,7}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    public enum PrincipalKind {
        PLAYER,
        STAFF,
        INTEGRATION,
        ANONYMOUS
    }

    public enum AccessClass {
        READ(30),
        MUTATE(10);

        private final long lifetimeSeconds;

        AccessClass(long lifetimeSeconds) {
            this.lifetimeSeconds = lifetimeSeconds;
        }

        public long lifetimeSeconds() {
            return lifetimeSeconds;
        }
    }

    public DelegatedContext {
        permissions = Set.copyOf(permissions);
    }

    public Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("ver", 1);
        claims.put("iss", ISSUER);
        claims.put("aud", audience);
        claims.put("presenter", presenter);
        claims.put("principalKind", principalKind.name());
        claims.put("sub", subject);
        put(claims, "sid", sessionId);
        claims.put("class", accessClass.name());
        claims.put("permissions", permissions.stream().sorted().toList());
        claims.put("scope", scopeClaim(scope));
        put(claims, "accountId", accountId);
        if (assurance != null) {
            claims.put("assurance", assurance);
        }
        if (authTime != null) {
            claims.put("authTime", authTime);
        }
        claims.put("decisionId", decisionId.toString());
        claims.put("grantVersion", grantVersion);
        claims.put("epoch", epoch);
        claims.put("iat", issuedAt);
        claims.put("exp", expiresAt);
        claims.put("jti", id.toString());
        if (binding != null) {
            claims.put("operation", binding.operation());
            claims.put("operationKey", binding.operationKey());
            claims.put("requestHash", binding.requestHash());
        }
        return claims;
    }

    private static void put(Map<String, Object> claims, String name, UUID value) {
        if (value != null) {
            claims.put(name, value.toString());
        }
    }

    private static Map<String, Object> scopeClaim(ContextScope scope) {
        Map<String, Object> claim = new LinkedHashMap<>();
        switch (scope) {
            case ContextScope.Platform platform -> claim.put("kind", "PLATFORM");
            case ContextScope.Tenant tenant -> {
                claim.put("kind", "TENANT");
                claim.put("tenantId", tenant.tenantId().toString());
            }
            case ContextScope.Book book -> {
                claim.put("kind", "BOOK");
                claim.put("tenantId", book.tenantId().toString());
                claim.put("bookId", book.bookId().toString());
                put(claim, "brandId", book.brandId());
            }
        }
        return claim;
    }

    /** The typed claims, or a refusal that names the claim. Signature, audience and time are judged elsewhere. */
    public static DelegatedContext read(Map<String, Object> claims) {
        if (number(claims, "ver") != 1) {
            throw new ContextRefused("VERSION");
        }
        if (!ISSUER.equals(claims.get("iss"))) {
            throw new ContextRefused("ISSUER");
        }
        PrincipalKind kind = constant(PrincipalKind.class, claims, "principalKind");
        AccessClass accessClass = constant(AccessClass.class, claims, "class");
        String subject = text(claims, "sub");
        if (subject.length() > 64) {
            throw new ContextRefused("SUB");
        }
        boolean person = kind == PrincipalKind.PLAYER || kind == PrincipalKind.STAFF;
        UUID sessionId = claims.containsKey("sid") ? uuid(claims, "sid") : null;
        String assurance = claims.containsKey("assurance") ? text(claims, "assurance") : null;
        Long authTime = claims.containsKey("authTime") ? number(claims, "authTime") : null;
        if (assurance != null && !Set.of("L1", "L2", "L3").contains(assurance)) {
            throw new ContextRefused("ASSURANCE");
        }
        if (person && (sessionId == null || assurance == null || authTime == null)) {
            throw new ContextRefused("PERSON_CLAIMS");
        }
        ContextScope scope = scope(claims.get("scope"));
        UUID accountId = claims.containsKey("accountId") ? uuid(claims, "accountId") : null;
        if (kind == PrincipalKind.ANONYMOUS
                && (!ANONYMOUS_SUBJECT.equals(subject)
                        || accessClass != AccessClass.READ
                        || !(scope instanceof ContextScope.Book)
                        || accountId != null
                        || sessionId != null)) {
            throw new ContextRefused("ANONYMOUS_CLAIMS");
        }
        long grantVersion = number(claims, "grantVersion");
        long epoch = number(claims, "epoch");
        if (grantVersion < 0 || epoch < 0) {
            throw new ContextRefused("NEGATIVE_NUMBER");
        }
        return new DelegatedContext(
                text(claims, "aud"),
                text(claims, "presenter"),
                kind,
                subject,
                sessionId,
                accessClass,
                permissions(claims.get("permissions")),
                scope,
                accountId,
                assurance,
                authTime,
                uuid(claims, "decisionId"),
                grantVersion,
                epoch,
                number(claims, "iat"),
                number(claims, "exp"),
                uuid(claims, "jti"),
                binding(claims, accessClass));
    }

    private static RequestBinding binding(Map<String, Object> claims, AccessClass accessClass) {
        if (accessClass != AccessClass.MUTATE) {
            return null;
        }
        String operation = text(claims, "operation");
        String key = text(claims, "operationKey");
        String hash = text(claims, "requestHash");
        if (!OPERATION.matcher(operation).matches()
                || key.length() > 128
                || !HASH.matcher(hash).matches()) {
            throw new ContextRefused("BINDING_SHAPE");
        }
        return new RequestBinding(operation, key, hash);
    }

    private static Set<String> permissions(Object claim) {
        if (!(claim instanceof List<?> listed) || listed.isEmpty() || listed.size() > 16) {
            throw new ContextRefused("PERMISSIONS");
        }
        Set<String> permissions = new LinkedHashSet<>();
        for (Object entry : listed) {
            if (!(entry instanceof String name) || !PERMISSION.matcher(name).matches() || !permissions.add(name)) {
                throw new ContextRefused("PERMISSIONS");
            }
        }
        return permissions;
    }

    private static ContextScope scope(Object claim) {
        if (!(claim instanceof Map<?, ?> given)) {
            throw new ContextRefused("SCOPE");
        }
        Map<String, Object> members = new LinkedHashMap<>();
        given.forEach((name, value) -> members.put(String.valueOf(name), value));
        String kind = text(members, "kind");
        Set<String> allowed = switch (kind) {
            case "PLATFORM" -> Set.of("kind");
            case "TENANT" -> Set.of("kind", "tenantId");
            case "BOOK" -> Set.of("kind", "tenantId", "bookId", "brandId");
            default -> throw new ContextRefused("SCOPE");
        };
        if (!allowed.containsAll(members.keySet())) {
            throw new ContextRefused("SCOPE");
        }
        return switch (kind) {
            case "PLATFORM" -> new ContextScope.Platform();
            case "TENANT" -> new ContextScope.Tenant(uuid(members, "tenantId"));
            default ->
                new ContextScope.Book(
                        uuid(members, "tenantId"),
                        uuid(members, "bookId"),
                        members.containsKey("brandId") ? uuid(members, "brandId") : null);
        };
    }

    private static String text(Map<String, Object> claims, String name) {
        if (claims.get(name) instanceof String value && !value.isEmpty()) {
            return value;
        }
        throw new ContextRefused("CLAIM_" + name);
    }

    private static long number(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        if (value instanceof Long number) {
            return number;
        }
        if (value instanceof Integer number) {
            return number;
        }
        throw new ContextRefused("CLAIM_" + name);
    }

    private static UUID uuid(Map<String, Object> claims, String name) {
        String value = text(claims, name);
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equals(value)) {
                return id;
            }
        } catch (IllegalArgumentException malformed) {
            throw new ContextRefused("CLAIM_" + name);
        }
        throw new ContextRefused("CLAIM_" + name);
    }

    private static <E extends Enum<E>> E constant(Class<E> type, Map<String, Object> claims, String name) {
        String value = text(claims, name);
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return constant;
            }
        }
        throw new ContextRefused("CLAIM_" + name);
    }
}
