package com.ebenyra.infrastructure.messaging;

import com.ebenyra.common.domain.exceptions.Problem;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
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
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers one record at a time and advances its own position after the handler returned. A position that the log
 * cannot continue, for lack of one, lost retention, truncation or another topic, is never skipped over: the handler
 * recovers from the owner first. A record that cannot be read, or that keeps failing, is kept as evidence and blocks
 * its event or else the whole consumer. A failure of the consumer's own database or of a remote owner moves nothing
 * and is not counted against the record.
 */
final class ListenerLoop {

    private static final int ATTEMPTS = 8;
    private static final long FIRST_DELAY_MILLIS = 200;

    private static final Logger LOG = LoggerFactory.getLogger(ListenerLoop.class);
    private static final Duration METADATA_WAIT = Duration.ofSeconds(5);

    private final BrokerProperties broker;
    private final JsonMapper json;
    private final FactHandler handler;
    private final ConsumerPositions positions;
    private final FactQuarantine quarantine;
    private final AtomicLong quarantined = new AtomicLong();
    private volatile boolean stalled;
    private volatile boolean blocked;
    /** The log end that consumption has to reach after a recovery; null when nothing is waited for. */
    private Map<TopicPartition, Long> target;

    private String topicId = "";
    private String failing = "";
    private int attempts;
    private volatile boolean running;
    private volatile KafkaConsumer<String, String> consumer;
    private boolean assigned;
    private boolean lost;
    private Admin admin;
    private long nextIdentityCheck;
    private Thread thread;

    ListenerLoop(
            BrokerProperties broker,
            JsonMapper json,
            FactHandler handler,
            ConsumerPositions positions,
            FactQuarantine quarantine) {
        this.quarantine = quarantine;
        this.broker = broker;
        this.json = json;
        this.handler = handler;
        this.positions = positions;
    }

    void bindTo(MeterRegistry registry) {
        Gauge.builder("ebenyra.facts.stalled", this, loop -> loop.stalled ? 1 : 0)
                .tag("producer", handler.producer())
                .register(registry);
        Gauge.builder("ebenyra.facts.blocked", this, loop -> loop.blocked ? 1 : 0)
                .tag("producer", handler.producer())
                .register(registry);
        FunctionCounter.builder("ebenyra.facts.quarantined", quarantined, AtomicLong::get)
                .tag("producer", handler.producer())
                .register(registry);
    }

    synchronized void start() {
        running = true;
        thread = new Thread(this::run, "fact-listener-" + handler.producer());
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
                    if (blocked && !positions.load(handler.group()).isEmpty()) {
                        // Only an operator, by forgetting the position, releases a blocked consumer.
                        pause();
                    } else if (!blocked && assigned && continuing() || assign()) {
                        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                            deliver(record);
                        }
                        catchUp();
                    } else {
                        pause();
                    }
                } catch (WakeupException stopping) {
                    throw stopping;
                } catch (InvalidOffsetException gone) {
                    LOG.error("The log of {} no longer continues the position; recovering", handler.producer(), gone);
                    // Forgotten on the next turn, where a database failure is tried again like any other.
                    stalled = true;
                    lost = true;
                } catch (RuntimeException failed) {
                    // The thread outlives a broker, database or recovery failure; nothing is passed over.
                    LOG.error("Consuming facts of {} failed and is tried again", handler.producer(), failed);
                    stalled = true;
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
        // While catching up after a finished recovery the consumer is not whole yet and reads on.
        if (held.isEmpty() || target == null && !handler.whole()) {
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
            stalled = true;
            return false;
        }
        TopicDescription topic = describe(name);
        topicId = topic.topicId().toString();
        // What was blocked is covered by the recovery that follows a forgotten position.
        blocked = false;
        target = null;
        List<TopicPartition> partitions = topic.partitions().stream()
                .map(info -> new TopicPartition(name, info.partition()))
                .toList();
        consumer.assign(partitions);
        Map<TopicPartition, Long> first = consumer.beginningOffsets(partitions, METADATA_WAIT);
        Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> end = ends(partitions);
        Map<Integer, ConsumerPositions.Position> held = positions.load(handler.group());
        boolean continues = handler.whole()
                && held.size() == partitions.size()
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
            LOG.warn(
                    "Facts of {} cannot be continued from the held position; recovering (state whole: {})",
                    handler.producer(),
                    handler.whole());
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
            // What was stated while recovering has to be read before the recovered state is served.
            target = ends(partitions).entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey, entry -> entry.getValue().offset()));
        }
        assigned = true;
        stalled = false;
        nextIdentityCheck = System.nanoTime() + METADATA_WAIT.toNanos();
        return true;
    }

    private Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> ends(List<TopicPartition> partitions) {
        return await(admin.listOffsets(
                        partitions.stream().collect(Collectors.toMap(partition -> partition, p -> OffsetSpec.latest())))
                .all());
    }

    private void catchUp() {
        if (target != null
                && !blocked
                && target.entrySet().stream()
                        .allMatch(end -> consumer.position(end.getKey(), METADATA_WAIT) >= end.getValue())) {
            handler.caughtUp();
            target = null;
        }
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
        ReceivedFact fact;
        try {
            fact = FactEnvelope.read(json, record.value());
        } catch (RuntimeException unreadable) {
            LOG.error("Record {} of partition {} is no fact", record.offset(), record.partition(), unreadable);
            block(record, null, "UNREADABLE");
            return;
        }
        try {
            handler.handle(fact);
        } catch (RuntimeException failed) {
            retry(record, fact, failed);
            return;
        }
        advance(record);
    }

    private void retry(ConsumerRecord<String, String> record, ReceivedFact fact, RuntimeException failed) {
        stalled = true;
        if (infrastructure(failed)) {
            LOG.error("Fact {} waits for its database or owner", fact.eventId(), failed);
            again(record);
            pause();
            return;
        }
        String at = topicId + "/" + record.partition() + "/" + record.offset();
        attempts = at.equals(failing) ? attempts + 1 : 1;
        failing = at;
        LOG.error("Handling fact {} failed, attempt {} of {}", fact.eventId(), attempts, ATTEMPTS, failed);
        if (attempts < ATTEMPTS) {
            again(record);
            pause(FIRST_DELAY_MILLIS << (attempts - 1));
        } else {
            block(record, fact, "HANDLING_FAILED");
        }
    }

    /** Blocks before it moves: a failure on the way leaves the position where it was. */
    private void block(ConsumerRecord<String, String> record, ReceivedFact fact, String reason) {
        boolean narrow = fact != null && handler.blockEvent(fact);
        if (!narrow) {
            handler.blockAll();
        }
        quarantine.keep(
                handler.group(),
                topicId,
                record.partition(),
                record.offset(),
                fact == null ? null : fact.eventId().toString(),
                narrow ? "EVENT" : "CONSUMER",
                reason,
                record.value() == null ? "" : record.value());
        quarantined.incrementAndGet();
        if (narrow) {
            advance(record);
        } else {
            blocked = true;
            LOG.warn("Consumption of facts of {} is blocked until it recovers", handler.producer());
            stalled = true;
            again(record);
        }
    }

    private void advance(ConsumerRecord<String, String> record) {
        stalled = false;
        if (!positions.advance(handler.group(), record.partition(), record.offset() + 1, record.leaderEpoch())) {
            assigned = false;
        }
    }

    private void again(ConsumerRecord<String, String> record) {
        consumer.seek(
                new TopicPartition(record.topic(), record.partition()),
                new OffsetAndMetadata(record.offset(), record.leaderEpoch(), ""));
    }

    private static boolean infrastructure(Throwable failed) {
        for (Throwable cause = failed; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException
                    || cause instanceof RecoverableDataAccessException
                    || cause instanceof NonTransientDataAccessResourceException
                    || cause instanceof TransactionException
                    || cause instanceof Problem problem && problem.retryable()) {
                return true;
            }
        }
        return false;
    }

    private void pause() {
        pause(1000);
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    synchronized void stop() {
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

    synchronized boolean isRunning() {
        return thread != null;
    }
}
