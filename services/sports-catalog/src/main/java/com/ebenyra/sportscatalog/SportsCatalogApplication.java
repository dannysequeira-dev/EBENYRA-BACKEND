package com.ebenyra.sportscatalog;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class SportsCatalogApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(SportsCatalogApplication.class)
                .properties("spring.config.name=sports-catalog");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
