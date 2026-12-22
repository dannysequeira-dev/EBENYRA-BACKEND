package com.ebenyra.archfixtures.modular.violations.unadmitted.domain.service.handlers;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Supplier;

/** A unit of work that gains an overload of an allowed name, which the interface does not declare. */
public interface OverloadedUnitOfWork extends UnitOfWork {

    <T> T admitted(AdmissionMode mode, Supplier<T> work);
}
