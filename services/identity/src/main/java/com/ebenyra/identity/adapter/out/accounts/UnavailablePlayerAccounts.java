package com.ebenyra.identity.adapter.out.accounts;

import com.ebenyra.identity.application.port.PlayerAccounts;
import java.util.Optional;
import java.util.UUID;

/** S03 does not exist before C4: no permission bound to an account is given. */
public final class UnavailablePlayerAccounts implements PlayerAccounts {

    @Override
    public Optional<UUID> account(UUID subjectId, UUID bookId) {
        return Optional.empty();
    }
}
