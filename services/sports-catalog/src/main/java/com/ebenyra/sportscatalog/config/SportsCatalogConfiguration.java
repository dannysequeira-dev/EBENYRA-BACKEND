package com.ebenyra.sportscatalog.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.sportscatalog.application.CatalogService;
import com.ebenyra.sportscatalog.application.port.CatalogFacts;
import com.ebenyra.sportscatalog.application.port.CatalogReceipts;
import com.ebenyra.sportscatalog.application.port.CatalogStore;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The composition root of S06. */
@Configuration(proxyBeanMethods = false)
public class SportsCatalogConfiguration {

    @Bean
    CatalogService catalogService(
            CatalogStore store,
            CatalogReceipts receipts,
            CatalogFacts facts,
            UnitOfWork transaction,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("catalog:read", "catalog:write"));
        return new CatalogService(store, receipts, facts, transaction);
    }
}
