package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Work;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/** Standing authority as a test states it. */
final class Standings implements Standing {

    private final Supplier<PersonAuthority.Answer> answer;

    Standings(Supplier<PersonAuthority.Answer> answer) {
        this.answer = answer;
    }

    static Standings granting() {
        return new Standings(() -> PersonAuthority.Answer.AUTHORIZED);
    }

    @Override
    public void ask(Scope scope, Work work, List<Scope> in) {
        // Nothing is remembered.
    }

    @Override
    public PersonAuthority.Answer verdict(Scope scope, Work work, String author, List<Scope> in) {
        return answer.get();
    }

    @Override
    public Optional<Attribution> responsible(Scope scope, Work work) {
        return Optional.empty();
    }
}
