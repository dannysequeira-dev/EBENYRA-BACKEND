package com.ebenyra.infrastructure.messaging;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.InvalidOffsetException;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers one record at a time and advances its own position after the handler returned. A record that keeps failing
 * blocks its partition. A position that the log cannot continue, for lack of one, lost retention, truncation or another
 * topic, is never skipped over: the handler recovers from the owner first. A record that is no fact at all is logged
 * and passed over, which is short of ADR-028 and has to become a quarantine before the broker is enabled.
 */
final class ListenerLoop implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(ListenerLoop.class);
    private static final Duration METADATA_WAIT = Duration.ofSeconds(5);

    private final BrokerProperties broker;
    private final JsonMapper json;
    private final FactHandler handler;
    private final ConsumerPositions positions;
    private volatile boolean running;
    private volatile KafkaConsumer<String, String> consumer;
    private boolean assigned;
    private boolean lost;
    private Admin admin;
    private long nextIdentityCheck;
    private Thread thread;

    ListenerLoop(BrokerProperties broker, JsonMapper json, FactHandler handler, ConsumerPositions positions) {
        this.broker = broker;
        this.json = json;
        this.handler = handler;
        this.positions = positions;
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
        settings.put("enable.auto.commit", "false");
        // An offset that is gone is an error to act on, never a place to jump from.
        settings.put("auto.offset.reset", "none");
        settings.put("max.poll.records", "1");
        settings.put("allow.auto.create.topics", "false");
        settings.put("metadata.max.age.ms", "5000");
        return new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer());
    }

    private void run() {
        try {
            while (running) {
                try {
                    if (consumer == null) {
                        consumer = connect();
                        assigned = false;
                    }
                    if (lost) {
                        positions.forget(handler.group());
                        lost = false;
                        assigned = false;
                    }
                    if (assigned && continuing() || assign()) {
                        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                            deliver(record);
                        }
                    } else {
                        pause();
                    }
                } catch (WakeupException stopping) {
                    throw stopping;
                } catch (InvalidOffsetException gone) {
                    LOG.error("The log of {} no longer continues the position; recovering", handler.producer(), gone);
                    // Forgotten on the next turn, where a database failure is tried again like any other.
                    lost = true;
                } catch (RuntimeException failed) {
                    // The thread outlives a broker, database or recovery failure; nothing is passed over.
                    LOG.error("Consuming facts of {} failed and is tried again", handler.producer(), failed);
                    assigned = false;
                    pause();
                }
            }
        } catch (WakeupException stopping) {
            // Asked to stop.
        } finally {
            if (consumer != null) {
                consumer.close();
            }
            if (admin != null) {
                admin.close(Duration.ofSeconds(1));
            }
        }
    }

    /** A position that was forgotten, or a topic that changed underneath, ends the assignment. */
    private boolean continuing() {
        Map<Integer, ConsumerPositions.Position> held = positions.load(handler.group());
        if (held.isEmpty()) {
            return false;
        }
        if (System.nanoTime() - nextIdentityCheck < 0) {
            return true;
        }
        nextIdentityCheck = System.nanoTime() + METADATA_WAIT.toNanos();
        TopicDescription topic = describe(BrokerProperties.topic(handler.producer()));
        return topic.partitions().size() == held.size()
                && held.values().stream()
                        .allMatch(position ->
                                position.topicId().equals(topic.topicId().toString()));
    }

    /** Stands where the held position says, recovering first when it cannot. False while there is no topic. */
    private boolean assign() {
        String name = BrokerProperties.topic(handler.producer());
        if (consumer.partitionsFor(name, METADATA_WAIT).isEmpty()) {
            return false;
        }
        TopicDescription topic = describe(name);
        String topicId = topic.topicId().toString();
        List<TopicPartition> partitions = topic.partitions().stream()
                .map(info -> new TopicPartition(name, info.partition()))
                .toList();
        consumer.assign(partitions);
        Map<TopicPartition, Long> first = consumer.beginningOffsets(partitions, METADATA_WAIT);
        Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> end = await(admin.listOffsets(
                        partitions.stream().collect(Collectors.toMap(partition -> partition, p -> OffsetSpec.latest())))
                .all());
        Map<Integer, ConsumerPositions.Position> held = positions.load(handler.group());
        boolean continues = held.size() == partitions.size()
                && partitions.stream().allMatch(partition -> {
                    ConsumerPositions.Position position = held.get(partition.partition());
                    return position != null
                            && position.topicId().equals(topicId)
                            && position.next() >= first.get(partition)
                            && position.next() <= end.get(partition).offset();
                });
        if (continues) {
            // With the epoch the client asks the broker whether the log still is the one the offset counted in.
            partitions.forEach(partition -> {
                ConsumerPositions.Position position = held.get(partition.partition());
                consumer.seek(partition, new OffsetAndMetadata(position.next(), position.leaderEpoch(), ""));
            });
        } else {
            positions.forget(handler.group());
            // The end taken before recovering: what arrives later is read, what the owner already covers is not.
            handler.recover();
            partitions.forEach(partition -> {
                ListOffsetsResult.ListOffsetsResultInfo at = end.get(partition);
                positions.start(
                        handler.group(),
                        partition.partition(),
                        new ConsumerPositions.Position(topicId, at.offset(), at.leaderEpoch()));
                consumer.seek(partition, new OffsetAndMetadata(at.offset(), at.leaderEpoch(), ""));
            });
        }
        assigned = true;
        nextIdentityCheck = System.nanoTime() + METADATA_WAIT.toNanos();
        return true;
    }

    /** A topic that was deleted and created again starts its offsets anew under another identity. */
    private TopicDescription describe(String name) {
        if (admin == null) {
            Map<String, Object> settings = new HashMap<>(broker.client());
            settings.put("bootstrap.servers", broker.bootstrap());
            admin = Admin.create(settings);
        }
        return await(admin.describeTopics(List.of(name)).allTopicNames()).get(name);
    }

    private static <T> T await(KafkaFuture<T> future) {
        try {
            return future.get(METADATA_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } catch (ExecutionException | TimeoutException failed) {
            throw new IllegalStateException("The broker did not answer", failed);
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
                consumer.seek(partition, new OffsetAndMetadata(record.offset(), record.leaderEpoch(), ""));
                pause();
                return;
            }
        }
        if (!positions.advance(handler.group(), record.partition(), record.offset() + 1, record.leaderEpoch())) {
            assigned = false;
        }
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
