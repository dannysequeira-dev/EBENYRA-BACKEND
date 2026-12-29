package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.EventCard;
import java.util.Optional;

/** Reads S06 for the name of an entry at one revision, which never changes once active. */
public interface CatalogNames {

    Optional<String> find(Scope scope, EventCard.Named named);
}
