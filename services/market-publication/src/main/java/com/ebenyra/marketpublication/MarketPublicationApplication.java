package com.ebenyra.marketpublication;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class MarketPublicationApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(MarketPublicationApplication.class)
                .properties("spring.config.name=market-publication");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
