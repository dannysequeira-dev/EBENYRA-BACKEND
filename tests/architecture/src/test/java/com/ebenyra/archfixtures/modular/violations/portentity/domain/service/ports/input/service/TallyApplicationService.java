package com.ebenyra.archfixtures.modular.violations.portentity.domain.service.ports.input.service;

import com.ebenyra.archfixtures.modular.violations.portentity.domain.core.entities.Tally;
import java.util.List;
import java.util.Optional;

public interface TallyApplicationService {

    void expire(Tally tally);

    Optional<Tally> latest();

    void all(List<? extends Tally> tallies);
}
