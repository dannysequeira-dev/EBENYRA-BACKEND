package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Who may hold which key. The rules cover one document and the whole registered history. */
final class TrustRules {

    private TrustRules() {}

    static Problem refused(String reason) {
        return Problem.invalid("INVALID_TRUST_DOCUMENT", reason);
    }

    /**
     * A principal has one role and one subject, a subject is one principal, a key identifier stays
     * with one principal and a key is listed once, so that no person or key can stand for both
     * authorities.
     */
    static void requireDistinctAuthorities(List<AuthorityKey> keys) {
        Map<String, AuthorityKey> principals = new HashMap<>();
        Map<String, String> subjects = new HashMap<>();
        Map<String, String> keyIds = new HashMap<>();
        Map<String, AuthorityKey> digests = new HashMap<>();
        for (AuthorityKey key : keys) {
            AuthorityKey known = principals.putIfAbsent(key.principalId(), key);
            if (known != null && known.role() != key.role()) {
                throw refused("A principal holds one role");
            }
            if (known != null && !known.subject().equals(key.subject())) {
                throw refused("A principal is one subject");
            }
            if (differs(subjects.putIfAbsent(key.normalisedSubject(), key.principalId()), key.principalId())) {
                throw refused("A subject is one principal");
            }
            if (differs(keyIds.putIfAbsent(key.keyId(), key.principalId()), key.principalId())) {
                throw refused("A key identifier stays with its principal");
            }
            if (digests.putIfAbsent(key.keyDigest(), key) != null) {
                throw refused("A public key is registered only once");
            }
        }
    }

    /**
     * No authority key may be a root key. Otherwise whoever holds one root would also hold an approval
     * key, or the other way round.
     *
     * @param rootDigests of every root that is configured, signs or is announced
     */
    static void requireNoRootKey(List<AuthorityKey> keys, Set<String> rootDigests) {
        if (keys.stream().anyMatch(key -> rootDigests.contains(key.keyDigest()))) {
            throw refused("A root key cannot be an authority key");
        }
    }

    private static boolean differs(String earlier, String current) {
        return earlier != null && !earlier.equals(current);
    }

    /**
     * The keys that a document adds to the registered ones. A registered version never changes, and
     * the rules hold over everything ever registered, so a retired key cannot come back under another
     * name.
     */
    static List<AuthorityKey> additions(List<AuthorityKey> registered, List<AuthorityKey> listed) {
        Map<String, AuthorityKey> known = new HashMap<>();
        registered.forEach(key -> known.put(version(key), key));
        List<AuthorityKey> added = new ArrayList<>();
        for (AuthorityKey key : listed) {
            AuthorityKey earlier = known.get(version(key));
            if (earlier == null) {
                added.add(key);
            } else if (!earlier.equals(key)) {
                throw refused("A registered key version cannot change");
            }
        }
        List<AuthorityKey> all = new ArrayList<>(registered);
        all.addAll(added);
        requireDistinctAuthorities(all);
        return List.copyOf(added);
    }

    private static String version(AuthorityKey key) {
        // A space cannot occur in a canonical value, so the pair has one text.
        return key.keyId() + " " + key.keyVersion();
    }
}
