package com.ebenyra.archfixtures.modular.violations.ormdomain.domain.core.entities;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class MappedTally {

    @Id
    private String id;

    public String id() {
        return id;
    }
}
