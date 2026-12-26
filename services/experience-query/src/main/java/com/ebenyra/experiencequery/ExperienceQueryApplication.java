package com.ebenyra.experiencequery;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class ExperienceQueryApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(ExperienceQueryApplication.class)
                .properties("spring.config.name=experience-query");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
