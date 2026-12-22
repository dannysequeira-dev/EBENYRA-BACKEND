package com.ebenyra.recoverycontrol.domain;

import static com.ebenyra.recoverycontrol.TrustFixtures.DEPLOYMENT;
import static com.ebenyra.recoverycontrol.TrustFixtures.block;
import static com.ebenyra.recoverycontrol.TrustFixtures.document;
import static com.ebenyra.recoverycontrol.TrustFixtures.signed;
import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static com.ebenyra.recoverycontrol.domain.AuthorityRole.FINANCIAL;
import static com.ebenyra.recoverycontrol.domain.AuthorityRole.TECHNICAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class TrustDocumentTest {

    private static final Signer TECHNICAL_ROOT = signer();
    private static final Signer FINANCIAL_ROOT = signer();
    private static final Signer TECHNICAL_KEY = signer();
    private static final Signer FINANCIAL_KEY = signer();

    private static final Block ALICE = block("alice", "subject-a", TECHNICAL, "key-a", 1, TECHNICAL_KEY);
    private static final Block BOB = block("bob", "subject-b", FINANCIAL, "key-b", 1, FINANCIAL_KEY);

    private static AcceptedRoots accepted(Signer technical, Signer financial) {
        return new AcceptedRoots(Set.of(technical.fingerprint()), Set.of(financial.fingerprint()));
    }

    private static final AcceptedRoots ACCEPTED = accepted(TECHNICAL_ROOT, FINANCIAL_ROOT);

    private static VerifiedTrustDocument verified(byte[] bytes) {
        return signed(bytes, TECHNICAL_ROOT, FINANCIAL_ROOT).verify(ACCEPTED);
    }

    private static VerifiedTrustDocument first() {
        return verified(document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB)));
    }

    private static CurrentTrust current(VerifiedTrustDocument document) {
        return new CurrentTrust(
                document.document().version(),
                document.document().digest(),
                document.signers(),
                document.document().nextRoots(),
                1);
    }

    private static void assertRefused(String code, ThrowingCallable attempt) {
        assertThatThrownBy(attempt)
                .isInstanceOfSatisfying(
                        Problem.class,
                        problem -> assertThat(problem.code())
                                .as(problem.getMessage())
                                .isEqualTo(code));
    }

    private static void assertInvalid(Block... blocks) {
        assertRefused(
                "INVALID_TRUST_DOCUMENT", () -> verified(document(1, TrustDocument.NO_PREVIOUS, List.of(blocks))));
    }

    @Test
    void aDoublySignedDocumentIsReadAsItWasWritten() {
        VerifiedTrustDocument verified = first();

        assertThat(verified.document().keys())
                .extracting(AuthorityKey::principalId, AuthorityKey::role, AuthorityKey::publicKey)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("alice", TECHNICAL, TECHNICAL_KEY.publicKey()),
                        org.assertj.core.groups.Tuple.tuple("bob", FINANCIAL, FINANCIAL_KEY.publicKey()));
        assertThat(verified.document().keys().getFirst().keyDigest()).isEqualTo(TECHNICAL_KEY.fingerprint());
        assertThat(verified.document().nextRoots()).isEmpty();
        assertThat(verified.succeed(Optional.empty(), List.of())).hasSize(2);
    }

    @Test
    void samePrincipalBothRolesRefused() {
        assertInvalid(ALICE, block("alice", "subject-a", FINANCIAL, "key-b", 1, FINANCIAL_KEY));
    }

    @Test
    void sameSubjectTwoPrincipalsRefused() {
        assertInvalid(ALICE, block("bob", "subject-a", FINANCIAL, "key-b", 1, FINANCIAL_KEY));
    }

    @Test
    void subjectsThatDifferOnlyInCaseAreOneSubject() {
        assertInvalid(ALICE, block("bob", "Subject-A", FINANCIAL, "key-b", 1, FINANCIAL_KEY));
    }

    @Test
    void subjectsAreComparedAfterNormalisation() {
        AuthorityKey composed = key("caf\u00e9");
        AuthorityKey decomposed = key("Cafe\u0301");

        assertThat(decomposed.normalisedSubject()).isEqualTo(composed.normalisedSubject());
        assertThat(key("subject-a").normalisedSubject())
                .isNotEqualTo(key("subject-b").normalisedSubject());
    }

    private static AuthorityKey key(String subject) {
        return new AuthorityKey(
                "p",
                subject,
                TECHNICAL,
                "k",
                1,
                TECHNICAL_KEY.publicKey(),
                TECHNICAL_KEY.fingerprint(),
                java.time.Instant.parse("2026-01-01T00:00:00Z"),
                java.time.Instant.parse("2027-01-01T00:00:00Z"));
    }

    @Test
    void aRootKeyCannotBeAnAuthorityKey() {
        // A configured root, whichever authority it is for.
        assertInvalid(ALICE, block("bob", "subject-b", FINANCIAL, "key-b", 1, FINANCIAL_ROOT));
        assertInvalid(block("alice", "subject-a", TECHNICAL, "key-a", 1, TECHNICAL_ROOT), BOB);
        assertInvalid(block("alice", "subject-a", TECHNICAL, "key-a", 1, FINANCIAL_ROOT), BOB);
        // A root that the document itself announces.
        Signer nextTechnical = signer();
        Block announced = block("carol", "subject-c", TECHNICAL, "key-c", 1, nextTechnical);
        byte[] announcing = document(
                DEPLOYMENT,
                1,
                TrustDocument.NO_PREVIOUS,
                List.of(ALICE, BOB, announced),
                Optional.of(new TrustRoots(nextTechnical.fingerprint(), signer().fingerprint())));
        assertRefused("INVALID_TRUST_DOCUMENT", () -> verified(announcing));
    }

    @Test
    void aRegisteredAuthorityKeyCannotLaterBeAnnouncedAsARoot() {
        VerifiedTrustDocument one = first();
        // The later document omits alice, but announces her key as the next technical root.
        byte[] two = document(
                DEPLOYMENT,
                2,
                one.document().digest(),
                List.of(BOB),
                Optional.of(new TrustRoots(TECHNICAL_KEY.fingerprint(), signer().fingerprint())));

        assertRefused(
                "INVALID_TRUST_DOCUMENT",
                () -> verified(two)
                        .succeed(Optional.of(current(one)), one.document().keys()));
    }

    @Test
    void samePublicKeyUnderTwoIdsRefused() {
        assertInvalid(ALICE, block("alice", "subject-a", TECHNICAL, "key-b", 1, TECHNICAL_KEY));
    }

    @Test
    void samePublicKeyTwoRolesRefused() {
        assertInvalid(ALICE, BOB.withPublicKey(TECHNICAL_KEY.documentKey()));
    }

    @Test
    void versionRegressionRefused() {
        VerifiedTrustDocument one = first();
        VerifiedTrustDocument two = verified(document(2, one.document().digest(), List.of(ALICE, BOB)));
        assertThat(two.succeed(Optional.of(current(one)), one.document().keys()))
                .isEmpty();

        // An older version, the same version, a gap and a wrong predecessor.
        assertRefused("TRUST_VERSION_CONFLICT", () -> one.succeed(Optional.of(current(two)), List.of()));
        assertRefused("TRUST_VERSION_CONFLICT", () -> two.succeed(Optional.of(current(two)), List.of()));
        VerifiedTrustDocument gap = verified(document(3, one.document().digest(), List.of(ALICE, BOB)));
        assertRefused("TRUST_VERSION_CONFLICT", () -> gap.succeed(Optional.of(current(one)), List.of()));
        VerifiedTrustDocument elsewhere = verified(document(2, "1".repeat(64), List.of(ALICE, BOB)));
        assertRefused("TRUST_VERSION_CONFLICT", () -> elsewhere.succeed(Optional.of(current(one)), List.of()));
        // The registry starts at version 1.
        assertRefused("TRUST_VERSION_CONFLICT", () -> two.succeed(Optional.empty(), List.of()));
    }

    @Test
    void oneRootSignatureRefused() {
        byte[] bytes = document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB));
        SignedTrustDocument both = signed(bytes, TECHNICAL_ROOT, FINANCIAL_ROOT);

        // One signature twice.
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> new SignedTrustDocument(
                                both.document(),
                                both.technicalRootKey(),
                                both.technicalSignature(),
                                both.financialRootKey(),
                                both.technicalSignature())
                        .verify(ACCEPTED));
        // One root presented as both.
        assertRefused(
                "INVALID_TRUST_DOCUMENT",
                () -> signed(bytes, TECHNICAL_ROOT, TECHNICAL_ROOT).verify(ACCEPTED));
        // A missing signature.
        assertRefused(
                "INVALID_TRUST_DOCUMENT",
                () -> new SignedTrustDocument(
                        both.document(),
                        both.technicalRootKey(),
                        both.technicalSignature(),
                        both.financialRootKey(),
                        null));
        // A second signer that configuration does not name, and the two roots swapped.
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> signed(bytes, TECHNICAL_ROOT, signer()).verify(ACCEPTED));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> signed(bytes, FINANCIAL_ROOT, TECHNICAL_ROOT).verify(ACCEPTED));
        // No configured root at all.
        assertRefused("RECOVERY_AUTHORIZATION_INVALID", () -> both.verify(new AcceptedRoots(Set.of(), Set.of())));
    }

    @Test
    void aSignatureOverOtherBytesIsRefused() {
        SignedTrustDocument original =
                signed(document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB)), TECHNICAL_ROOT, FINANCIAL_ROOT);
        byte[] altered = document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE));

        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> new SignedTrustDocument(
                                Base64.getEncoder().encodeToString(altered),
                                original.technicalRootKey(),
                                original.technicalSignature(),
                                original.financialRootKey(),
                                original.financialSignature())
                        .verify(ACCEPTED));
    }

    @Test
    void aRootAcceptedForBothAuthoritiesIsRefused() {
        assertRefused("INVALID_TRUST_DOCUMENT", () -> accepted(TECHNICAL_ROOT, TECHNICAL_ROOT));
    }

    @Test
    void aSmallOrderAuthorityKeyOrRootIsRefused() {
        // The identity point, written as an Ed25519 key.
        byte[] identity = HexFormat.of().parseHex("302a300506032b657003210001" + "00".repeat(31));

        assertRefused(
                "INVALID_PUBLIC_KEY",
                () -> verified(document(
                        1,
                        TrustDocument.NO_PREVIOUS,
                        List.of(ALICE.withPublicKey(
                                Base64.getUrlEncoder().withoutPadding().encodeToString(identity))))));
        byte[] bytes = document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB));
        SignedTrustDocument both = signed(bytes, TECHNICAL_ROOT, FINANCIAL_ROOT);
        assertRefused(
                "INVALID_PUBLIC_KEY",
                () -> new SignedTrustDocument(
                                both.document(),
                                Base64.getEncoder().encodeToString(identity),
                                both.technicalSignature(),
                                both.financialRootKey(),
                                both.financialSignature())
                        .verify(ACCEPTED));
    }

    @Test
    void aKeyIdentifierStaysWithItsPrincipalWhileItsVersionsRotate() {
        VerifiedTrustDocument one = first();
        Block rotated = block("alice", "subject-a", TECHNICAL, "key-a", 2, signer());
        VerifiedTrustDocument two = verified(document(2, one.document().digest(), List.of(ALICE, rotated, BOB)));

        assertThat(two.succeed(Optional.of(current(one)), one.document().keys()))
                .extracting(AuthorityKey::keyVersion)
                .containsExactly(2);
        assertInvalid(ALICE, block("carol", "subject-c", TECHNICAL, "key-a", 2, signer()));
    }

    @Test
    void nothingEverRegisteredCanBeChangedOrReused() {
        VerifiedTrustDocument one = first();
        List<AuthorityKey> registered = one.document().keys();
        String previous = one.document().digest();

        for (List<Block> listed : List.of(
                // The same version with another validity, then with another key.
                List.of(ALICE.withNotAfter("2028-01-01T00:00:00Z"), BOB),
                List.of(ALICE.withPublicKey(signer().documentKey()), BOB),
                // A retired key under a new name, a moved identifier, and a principal or subject
                // that takes the other role.
                List.of(block("carol", "subject-c", FINANCIAL, "key-c", 1, TECHNICAL_KEY)),
                List.of(block("carol", "subject-c", TECHNICAL, "key-a", 2, signer())),
                List.of(block("alice", "subject-a", FINANCIAL, "key-c", 1, signer())),
                List.of(block("carol", "subject-a", FINANCIAL, "key-c", 1, signer())))) {
            VerifiedTrustDocument next = verified(document(2, previous, listed));
            assertRefused("INVALID_TRUST_DOCUMENT", () -> next.succeed(Optional.of(current(one)), registered));
        }
    }

    @Test
    void theRootsChangeOnlyAsAnnounced() {
        Signer newTechnical = signer();
        Signer newFinancial = signer();
        AcceptedRoots both = new AcceptedRoots(
                Set.of(TECHNICAL_ROOT.fingerprint(), newTechnical.fingerprint()),
                Set.of(FINANCIAL_ROOT.fingerprint(), newFinancial.fingerprint()));
        VerifiedTrustDocument unannounced = first();
        VerifiedTrustDocument takeover = signed(
                        document(2, unannounced.document().digest(), List.of(ALICE, BOB)), newTechnical, newFinancial)
                .verify(both);
        assertRefused("INVALID_TRUST_DOCUMENT", () -> takeover.succeed(Optional.of(current(unannounced)), List.of()));

        VerifiedTrustDocument announcing = verified(document(
                DEPLOYMENT,
                1,
                TrustDocument.NO_PREVIOUS,
                List.of(ALICE, BOB),
                Optional.of(new TrustRoots(newTechnical.fingerprint(), newFinancial.fingerprint()))));
        VerifiedTrustDocument activation = signed(
                        document(2, announcing.document().digest(), List.of(ALICE, BOB)), newTechnical, newFinancial)
                .verify(both);
        assertThat(activation.succeed(
                        Optional.of(current(announcing)), announcing.document().keys()))
                .isEmpty();
    }

    @Test
    void anythingButTheCanonicalFormIsRefused() {
        String canonical =
                new String(document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB)), StandardCharsets.UTF_8);

        for (String altered : List.of(
                canonical.replace("\n", "\r\n"),
                canonical + "extra=1\n",
                canonical.replaceFirst("subject=subject-a\n", ""),
                canonical.replaceFirst("role=TECHNICAL", "role=technical"),
                canonical.replaceFirst("version=1\n", "version=01\n"),
                canonical.replaceFirst("key-version=1", "key-version=0"),
                canonical.replaceFirst("previous-digest=0", "previous-digest=A"),
                canonical.replaceFirst("2026-01-01T00:00:00Z", "2026-01-01T00:00:00.5Z"),
                canonical.replaceFirst("2026-01-01T00:00:00Z", "2026-01-01T24:00:00Z"),
                canonical.replaceFirst("2026-01-01T00:00:00Z", "2026-02-30T00:00:00Z"),
                canonical.replace("ebenyra-recovery-trust/1", "ebenyra-recovery-trust/2"))) {
            assertThatThrownBy(() -> TrustDocument.parse(altered.getBytes(StandardCharsets.UTF_8)))
                    .as(altered)
                    .isInstanceOf(Problem.class);
        }
        // Keys out of order, listed twice, or already expired when they start.
        assertInvalid(BOB, ALICE);
        assertInvalid(ALICE, ALICE);
        assertInvalid(ALICE.withNotAfter("2026-01-01T00:00:00Z"));
        assertThatThrownBy(() -> TrustDocument.parse(new byte[70_000])).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> TrustDocument.parse(new byte[0])).isInstanceOf(Problem.class);
    }
}
