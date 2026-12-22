package com.ebenyra.archfixtures.modular.violations.sliceapplication.application.rest.controllers;

import com.ebenyra.archfixtures.modular.violations.sliceapplication.application.scheduling.Worker;

public final class WorkerCallingController {

    public long read(Worker other) {
        return other.value();
    }
}
