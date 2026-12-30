package com.ebenyra.archfixtures.modular.violations.ormweb.adapter.in.web;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class LeakedRow {

    @Id
    private String id;

    public String id() {
        return id;
    }
}
