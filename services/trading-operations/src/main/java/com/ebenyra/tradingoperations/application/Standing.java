package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Work;
import java.util.List;
import java.util.Optional;

/** What automatic work asks about the person responsible for it. */
public interface Standing {

    /** Asks the identity owner. Never inside a transaction. */
    void ask(Scope scope, Work work, List<Scope> in);

    /** Inside a transaction: from what was asked recently. @param author the stored author of the work */
    PersonAuthority.Answer verdict(Scope scope, Work work, String author, List<Scope> in);

    /** Inside a transaction. */
    Optional<Attribution> responsible(Scope scope, Work work);
}
