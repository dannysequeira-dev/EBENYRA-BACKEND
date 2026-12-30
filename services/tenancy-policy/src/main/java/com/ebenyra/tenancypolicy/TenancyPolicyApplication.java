package com.ebenyra.tenancypolicy;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class TenancyPolicyApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(TenancyPolicyApplication.class)
                .properties("spring.config.name=tenancy-policy");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
