package com.ebenyra.reconciliation;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ReconciliationApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(ReconciliationApplication.class)
                .properties("spring.config.name=reconciliation");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
