package com.ebenyra.sportsfeedadapter;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class SportsFeedAdapterApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(SportsFeedAdapterApplication.class)
                .properties("spring.config.name=sports-feed-adapter");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
