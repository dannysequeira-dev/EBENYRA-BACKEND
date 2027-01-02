package com.ebenyra.identity.adapter.out.passkey;

import com.ebenyra.identity.application.port.PasskeyVerifier;
import com.webauthn4j.WebAuthnManager;
import com.webauthn4j.converter.AttestedCredentialDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.credential.CredentialRecordImpl;
import com.webauthn4j.data.AuthenticationParameters;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.RegistrationParameters;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * WebAuthn through webauthn4j, the engine of Spring Security WebAuthn (ADR-029). Attestation is not judged: any
 * authenticator may be enrolled by the person who holds the session. User verification is required for both ceremonies.
 */
public final class Webauthn4jVerifier implements PasskeyVerifier {

    private static final List<PublicKeyCredentialParameters> ALGORITHMS = List.of(
            new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256),
            new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.RS256));

    private final ObjectConverter converter = new ObjectConverter();
    private final WebAuthnManager manager = WebAuthnManager.createNonStrictWebAuthnManager(converter);
    private final AttestedCredentialDataConverter credentials = new AttestedCredentialDataConverter(converter);
    private final String rpId;
    private final Set<Origin> origins;

    public Webauthn4jVerifier(String rpId, List<String> origins) {
        this.rpId = rpId == null ? "" : rpId;
        this.origins = origins.stream().map(Origin::new).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean available() {
        return !rpId.isBlank() && !origins.isEmpty();
    }

    @Override
    public String relyingParty() {
        return rpId;
    }

    @Override
    public Optional<Registered> register(String response, String challenge) {
        try {
            var data = manager.verifyRegistrationResponseJSON(
                    response, new RegistrationParameters(server(challenge), ALGORITHMS, true, true));
            var authenticator =
                    Objects.requireNonNull(data.getAttestationObject()).getAuthenticatorData();
            var credential = Objects.requireNonNull(authenticator.getAttestedCredentialData());
            return Optional.of(new Registered(
                    credential.getCredentialId(), credentials.convert(credential), authenticator.getSignCount()));
        } catch (RuntimeException refused) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<byte[]> credentialId(String response) {
        try {
            return Optional.of(manager.parseAuthenticationResponseJSON(response).getCredentialId());
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<Long> verify(String response, String challenge, byte[] data, long signCount) {
        try {
            var record = new CredentialRecordImpl(
                    new NoneAttestationStatement(),
                    true,
                    null,
                    null,
                    signCount,
                    credentials.convert(data),
                    null,
                    null,
                    null,
                    null);
            var verified = manager.verifyAuthenticationResponseJSON(
                    response,
                    new AuthenticationParameters(
                            server(challenge),
                            record,
                            List.of(record.getAttestedCredentialData().getCredentialId()),
                            true,
                            true));
            return Optional.of(
                    Objects.requireNonNull(verified.getAuthenticatorData()).getSignCount());
        } catch (RuntimeException refused) {
            return Optional.empty();
        }
    }

    private ServerProperty server(String challenge) {
        return ServerProperty.builder()
                .origins(origins)
                .rpId(rpId)
                .challenge(new DefaultChallenge(challenge.getBytes(StandardCharsets.UTF_8)))
                .build();
    }
}
