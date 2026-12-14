package com.ebenyra.archfixtures.modular.compliant.domain.service.ports.output;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;

public interface CounterNotifier {

    void changed(CounterDto counter);
}
