package com.ebenyra.archfixtures.violations.authlibrary;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Password hashing outside S02. */
public class OwnPasswords {

    public Argon2PasswordEncoder encoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
