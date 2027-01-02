package com.ebenyra.archfixtures.violations.edgedoor;

import com.ebenyra.infrastructure.edgeauthentication.EdgeRoutes;
import java.util.List;

/** A second door for people outside the API gateway. */
public class SecondDoor {

    public EdgeRoutes open() {
        return new EdgeRoutes(List.of(), "staff.invalid", "", false);
    }
}
