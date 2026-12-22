package com.ebenyra.archfixtures.violations.escapingcharset;

import java.nio.charset.Charset;

public final class CharsetChoosingVerifier {

    public Charset charset(String name) {
        return Charset.forName(name);
    }
}
