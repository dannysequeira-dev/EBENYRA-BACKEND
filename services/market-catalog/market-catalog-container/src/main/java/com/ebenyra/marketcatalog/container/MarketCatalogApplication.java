package com.ebenyra.marketcatalog.container;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class MarketCatalogApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(MarketCatalogApplication.class)
                .properties("spring.config.name=market-catalog");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
