package com.ebenyra.identity.application.port;

import java.util.Optional;
import java.util.UUID;

/** S03 names the account of a subject in a book. Its commercial state is judged by the owner of an operation. */
public interface PlayerAccounts {

    Optional<UUID> account(UUID subjectId, UUID bookId);
}
