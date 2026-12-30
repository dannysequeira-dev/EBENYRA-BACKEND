package com.ebenyra.archfixtures.modular.ormfirst.adapter.out.persistence;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class StoredRow {

    @Id
    private String id;

    public String id() {
        return id;
    }
}
