package com.ebenyra.probabilitymodel;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class ProbabilityModelApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(ProbabilityModelApplication.class)
                .properties("spring.config.name=probability-model");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
