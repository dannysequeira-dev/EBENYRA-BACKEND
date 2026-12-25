package com.ebenyra.tradingoperations;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class TradingOperationsApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(TradingOperationsApplication.class)
                .properties("spring.config.name=trading-operations");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
