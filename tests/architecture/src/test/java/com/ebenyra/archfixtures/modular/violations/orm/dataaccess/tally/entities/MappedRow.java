package com.ebenyra.archfixtures.modular.violations.orm.dataaccess.tally.entities;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class MappedRow {

    @Id
    private String id;

    public String id() {
        return id;
    }
}
