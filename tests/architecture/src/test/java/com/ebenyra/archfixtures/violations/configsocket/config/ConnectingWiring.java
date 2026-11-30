package com.ebenyra.archfixtures.violations.configsocket.config;

import java.io.IOException;
import java.net.Socket;

public final class ConnectingWiring {

    public Socket probe(String host) throws IOException {
        return new Socket(host, 80);
    }
}
