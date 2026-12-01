package com.ebenyra.recoverycontrol;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RecoveryControlApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(RecoveryControlApplication.class)
                .properties("spring.config.name=recovery-control");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
