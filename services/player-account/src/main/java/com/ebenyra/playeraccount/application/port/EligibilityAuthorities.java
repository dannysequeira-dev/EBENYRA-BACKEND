package com.ebenyra.playeraccount.application.port;

import com.ebenyra.playeraccount.domain.Eligibility;
import java.util.List;
import java.util.UUID;

/**
 * The authorities beside S03. Each is asked with the subject as well as the account, so that a protection can cover
 * every account of the identity. One that is not configured or does not answer is UNAVAILABLE. Asked outside any
 * transaction.
 */
public interface EligibilityAuthorities {

    List<Eligibility.Check> ask(UUID tenantId, UUID bookId, UUID accountId, UUID subjectId, String operation);
}
