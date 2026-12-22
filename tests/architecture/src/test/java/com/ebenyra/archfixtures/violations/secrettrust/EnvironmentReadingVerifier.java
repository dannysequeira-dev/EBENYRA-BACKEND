package com.ebenyra.archfixtures.violations.secrettrust;

public final class EnvironmentReadingVerifier {

    public String anchor() {
        return System.getenv("TRUST_ANCHOR");
    }

    public String root() {
        return System.getProperty("trust.root");
    }

    public boolean lenient() {
        return Boolean.getBoolean("trust.lenient");
    }
}
