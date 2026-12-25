package com.ebenyra.archfixtures.violations.brokerclient;

import org.apache.kafka.clients.producer.ProducerRecord;

/** A broker record built outside the transport module. */
public class DirectPublisher {

    public ProducerRecord<String, String> record(String fact) {
        return new ProducerRecord<>("topic", fact);
    }
}
