package com.ebenyra.eventlifecycle.container;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class EventLifecycleApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(EventLifecycleApplication.class)
                .properties("spring.config.name=event-lifecycle");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
