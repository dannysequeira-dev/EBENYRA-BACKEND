package com.ebenyra.playeraccount;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class PlayerAccountApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(PlayerAccountApplication.class)
                .properties("spring.config.name=player-account");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
