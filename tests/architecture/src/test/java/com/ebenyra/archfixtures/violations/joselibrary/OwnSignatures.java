package com.ebenyra.archfixtures.violations.joselibrary;

import com.nimbusds.jose.JWSAlgorithm;

/** Signing outside S02. */
public class OwnSignatures {

    public JWSAlgorithm algorithm() {
        return JWSAlgorithm.HS256;
    }
}
