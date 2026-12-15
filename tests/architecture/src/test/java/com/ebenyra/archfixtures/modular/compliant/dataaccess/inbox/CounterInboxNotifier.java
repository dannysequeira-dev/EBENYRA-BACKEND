package com.ebenyra.archfixtures.modular.compliant.dataaccess.inbox;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.output.CounterNotifier;

/** The service-owned inbox of data access: a flat package that the standard names. */
public final class CounterInboxNotifier implements CounterNotifier {

    @Override
    public void changed(CounterDto counter) {}
}
