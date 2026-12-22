package com.ebenyra.wallet.container;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class WalletApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(WalletApplication.class).properties("spring.config.name=wallet");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
