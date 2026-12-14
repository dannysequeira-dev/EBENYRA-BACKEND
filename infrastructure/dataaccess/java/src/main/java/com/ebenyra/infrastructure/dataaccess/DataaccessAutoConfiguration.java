package com.ebenyra.infrastructure.dataaccess;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.UnitOfWork;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires the transaction boundary every persistent service shares. */
@AutoConfiguration(
        afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration")
public class DataaccessAutoConfiguration {

    @Bean
    UnitOfWork unitOfWork(PlatformTransactionManager transactionManager, ObjectProvider<AdmissionGate> gate) {
        // A service that wires the fence has a gate. There is no setting that removes it.
        return new SpringUnitOfWork(transactionManager, gate.getIfAvailable());
    }
}
