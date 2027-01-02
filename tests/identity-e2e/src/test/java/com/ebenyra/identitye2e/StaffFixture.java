package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;

import java.time.Duration;
import java.util.UUID;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/**
 * Staff subjects and sessions written by the owner of the database: invitations and second factors come with a later
 * slice, so no deployed path creates them yet.
 */
final class StaffFixture {

    private static final String REALM = "00000000-0000-4000-8000-0000000000f0";

    private StaffFixture() {}

    static String subject() {
        String email = IdentityStack.email();
        UUID id = UUID.randomUUID();
        String hash = new Argon2PasswordEncoder(16, 32, 1, 47_104, 2).encode(PASSWORD);
        IdentityStack.asOwner(
                "INSERT INTO subject VALUES ('" + id + "', '" + REALM + "', 'ACTIVE', 1, 1, now(), NULL)",
                "INSERT INTO login_name VALUES ('" + id + "', '" + REALM + "', '" + email + "', now())",
                "INSERT INTO password_credential VALUES ('" + id + "', '" + hash + "', now(), NULL)");
        return email;
    }

    /** The handle of a session that was opened this long ago on the clock of the service. */
    static String session(Duration age) {
        String email = subject();
        String handle = "staff-" + UUID.randomUUID();
        String at = IdentityStack.CLOCK.instant().minus(age).toString();
        IdentityStack.asOwner("INSERT INTO session (id, handle_digest, subject_id, realm_id, assurance, "
                + "authenticated_at, created_at, last_activity_at, idle_seconds, expires_at, epoch) SELECT '"
                + UUID.randomUUID() + "', '" + TenancyStack.sha(handle) + "', subject_id, realm_id, 'L2', '" + at
                + "', '" + at + "', '" + at + "', 900, timestamptz '" + at + "' + interval '8 hours', "
                + "(SELECT epoch FROM security_epoch) FROM login_name WHERE email = '" + email + "'");
        return handle;
    }
}
