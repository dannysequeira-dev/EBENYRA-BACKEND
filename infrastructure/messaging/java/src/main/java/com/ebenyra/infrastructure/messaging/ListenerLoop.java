package com.ebenyra.infrastructure.messaging;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers one record at a time and commits its offset after the handler returned. A record that keeps failing blocks
 * its partition. A record that is no fact at all is logged and passed over, and the position is the broker's: both are
 * short of ADR-028, which requires quarantine and a consumer-held position before the broker is enabled.
 */
final class ListenerLoop implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(ListenerLoop.class);

    private final BrokerProperties broker;
    private final JsonMapper json;
    private final FactHandler handler;
    private volatile boolean running;
    private volatile KafkaConsumer<String, String> consumer;
    private Thread thread;

    ListenerLoop(BrokerProperties broker, JsonMapper json, FactHandler handler) {
        this.broker = broker;
        this.json = json;
        this.handler = handler;
    }

    @Override
    public synchronized void start() {
        running = true;
        thread = new Thread(this::run, "fact-listener");
        thread.start();
    }

    /** Connects on the listener's own thread, so that a service starts while the broker cannot be resolved. */
    private KafkaConsumer<String, String> connect() {
        Map<String, Object> settings = new HashMap<>(broker.client());
        settings.put("bootstrap.servers", broker.bootstrap());
        settings.put("group.id", handler.group());
        settings.put("enable.auto.commit", "false");
        settings.put("auto.offset.reset", "earliest");
        settings.put("max.poll.records", "1");
        settings.put("allow.auto.create.topics", "false");
        settings.put("metadata.max.age.ms", "5000");
        KafkaConsumer<String, String> connected =
                new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer());
        connected.subscribe(List.of(BrokerProperties.topic(handler.producer())));
        return connected;
    }

    private void run() {
        try {
            while (running) {
                try {
                    if (consumer == null) {
                        consumer = connect();
                    }
                    for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                        deliver(record);
                    }
                } catch (WakeupException stopping) {
                    throw stopping;
                } catch (RuntimeException failed) {
                    // The thread outlives a broker or commit failure; an uncommitted record comes again.
                    LOG.error("Consuming facts of {} failed and is tried again", handler.producer(), failed);
                    pause();
                }
            }
        } catch (WakeupException stopping) {
            // Asked to stop.
        } finally {
            if (consumer != null) {
                consumer.close();
            }
        }
    }

    private void deliver(ConsumerRecord<String, String> record) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        ReceivedFact fact = null;
        try {
            fact = FactEnvelope.read(json, record.value());
        } catch (RuntimeException unreadable) {
            LOG.error("Record {} of {} is no fact and is passed over", record.offset(), partition, unreadable);
        }
        if (fact != null) {
            try {
                handler.handle(fact);
            } catch (RuntimeException failed) {
                LOG.error("Handling fact {} failed and is tried again", fact.eventId(), failed);
                consumer.seek(partition, record.offset());
                pause();
                return;
            }
        }
        consumer.commitSync(Map.of(partition, new OffsetAndMetadata(record.offset() + 1)));
    }

    private void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    @Override
    public synchronized void stop() {
        if (thread != null) {
            running = false;
            if (consumer != null) {
                consumer.wakeup();
            }
            try {
                thread.join(10_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return thread != null;
    }
}
