package com.ebenyra.archfixtures.modular.compliant.domain.service.services;

import com.ebenyra.archfixtures.modular.compliant.domain.core.entities.Counter;
import com.ebenyra.archfixtures.modular.compliant.domain.core.valueobjects.CounterId;
import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.dataaccess.CounterRepository;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.output.CounterNotifier;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;

public final class CounterApplicationServiceImpl implements CounterApplicationService {

    private final CounterRepository counters;
    private final CounterNotifier notifier;
    private final UnitOfWork unitOfWork;

    public CounterApplicationServiceImpl(CounterRepository counters, CounterNotifier notifier, UnitOfWork unitOfWork) {
        this.counters = counters;
        this.notifier = notifier;
        this.unitOfWork = unitOfWork;
    }

    @Override
    public CounterDto increment(IncrementCommand command) {
        CounterDto result = unitOfWork.admitted(AdmissionMode.REGULAR, transaction -> {
            Counter counter = counters.find(new CounterId(command.counterId())).incremented();
            CounterRepository.Stored stored = counters.store(counter);
            return new CounterDto(counter.id().value(), stored.total());
        });
        notifier.changed(result);
        return result;
    }
}
