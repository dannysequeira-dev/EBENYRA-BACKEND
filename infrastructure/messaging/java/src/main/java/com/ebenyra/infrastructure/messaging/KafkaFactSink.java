package com.ebenyra.infrastructure.messaging;

import com.ebenyra.infrastructure.outbox.FactSink;
import com.ebenyra.infrastructure.outbox.Inbox;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends with every replica acknowledging and without compression. */
final class KafkaFactSink implements FactSink, AutoCloseable {

    private final Map<String, Object> settings;
    private final JsonMapper json;
    private KafkaProducer<String, String> producer;

    KafkaFactSink(BrokerProperties broker, JsonMapper json) {
        this.settings = new HashMap<>(broker.client());
        settings.put("bootstrap.servers", broker.bootstrap());
        settings.put("acks", "all");
        settings.put("enable.idempotence", "true");
        settings.put("compression.type", "none");
        settings.put("max.block.ms", "5000");
        settings.put("request.timeout.ms", "5000");
        settings.put("delivery.timeout.ms", "10000");
        this.json = json;
    }

    /** Built on first use, so that a service starts while the broker cannot be resolved. */
    private synchronized KafkaProducer<String, String> producer() {
        if (producer == null) {
            producer = new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer());
        }
        return producer;
    }

    @Override
    public void send(Inbox.Fact fact, JsonNode record) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A fact is never published inside a database transaction");
        }
        try {
            producer()
                    .send(new ProducerRecord<>(
                            BrokerProperties.topic(fact.producer()),
                            FactEnvelope.key(fact),
                            FactEnvelope.write(json, fact, record)))
                    .get(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending a fact", interrupted);
        } catch (ExecutionException | TimeoutException failed) {
            throw new IllegalStateException("The broker did not accept a fact", failed);
        }
    }

    @Override
    public synchronized void close() {
        if (producer != null) {
            producer.close(java.time.Duration.ofSeconds(5));
            producer = null;
        }
    }
}
