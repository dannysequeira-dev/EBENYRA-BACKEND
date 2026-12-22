package com.ebenyra.archfixtures.modular.violations.deaflistener.messaging.listeners;

public final class DeafListener {

    public void on(String message) {
        Thread.onSpinWait();
    }
}
