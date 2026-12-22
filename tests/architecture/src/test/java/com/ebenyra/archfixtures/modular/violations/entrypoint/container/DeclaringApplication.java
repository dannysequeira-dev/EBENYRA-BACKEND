package com.ebenyra.archfixtures.modular.violations.entrypoint.container;

import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class DeclaringApplication {

    String repair() {
        return "repaired";
    }
}
