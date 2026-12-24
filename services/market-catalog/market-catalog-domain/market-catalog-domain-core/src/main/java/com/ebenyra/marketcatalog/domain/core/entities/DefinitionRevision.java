package com.ebenyra.marketcatalog.domain.core.entities;

import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;

/** The content of one revision: a type schema or a template binding, never both. */
public record DefinitionRevision(
        int revision, boolean active, String name, TypeSchema type, TemplateBinding template) {}
