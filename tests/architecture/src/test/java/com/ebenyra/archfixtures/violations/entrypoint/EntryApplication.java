package com.ebenyra.archfixtures.violations.entrypoint;

import org.springframework.context.annotation.Bean;

public final class EntryApplication {

    @Bean
    Runnable repair() {
        return () -> {};
    }
}
