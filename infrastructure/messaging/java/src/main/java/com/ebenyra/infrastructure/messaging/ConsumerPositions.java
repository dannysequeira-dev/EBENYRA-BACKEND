package com.ebenyra.infrastructure.messaging;

import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Where each consumer stands in the log, kept in its own database (ADR-028). A position is written after the effect of
 * a record, so it may lag and never leads, and a restored database rewinds with it.
 */
public class ConsumerPositions {

    private final JdbcClient jdbc;

    public ConsumerPositions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The next offset to read of a partition of the topic with this identity, and the leader epoch under which the
     * record before it was written: an offset alone does not show that a cut log has grown past it again.
     */
    record Position(String topicId, long next, Optional<Integer> leaderEpoch) {}

    Map<Integer, Position> load(String consumer) {
        Map<Integer, Position> positions = new LinkedHashMap<>();
        jdbc.sql(
                        "SELECT partition_no, topic_id, next_offset, leader_epoch FROM consumer_position WHERE consumer = :consumer")
                .param("consumer", consumer)
                .query((row, n) -> Map.entry(
                        row.getInt("partition_no"),
                        new Position(
                                row.getString("topic_id"),
                                row.getLong("next_offset"),
                                Optional.ofNullable(row.getObject("leader_epoch", Integer.class)))))
                .list()
                .forEach(entry -> positions.put(entry.getKey(), entry.getValue()));
        return positions;
    }

    /** Sets the position of a partition, whether or not one was held. */
    void start(String consumer, int partition, Position position) {
        jdbc.sql("""
                        INSERT INTO consumer_position (consumer, partition_no, topic_id, next_offset, leader_epoch)
                        VALUES (:consumer, :partition, :topic, :next, :epoch)
                        ON CONFLICT (consumer, partition_no)
                        DO UPDATE SET topic_id = :topic, next_offset = :next, leader_epoch = :epoch""")
                .param("consumer", consumer)
                .param("partition", partition)
                .param("topic", position.topicId())
                .param("next", position.next())
                .param("epoch", position.leaderEpoch().orElse(null), Types.INTEGER)
                .update();
    }

    /** Answers false when the position was forgotten meanwhile: the consumer has to recover. */
    boolean advance(String consumer, int partition, long next, Optional<Integer> leaderEpoch) {
        return jdbc.sql("""
                        UPDATE consumer_position SET next_offset = :next, leader_epoch = :epoch
                        WHERE consumer = :consumer AND partition_no = :partition""")
                        .param("next", next)
                        .param("epoch", leaderEpoch.orElse(null), Types.INTEGER)
                        .param("consumer", consumer)
                        .param("partition", partition)
                        .update()
                == 1;
    }

    /** The consumer recovers from its owner before it reads on. */
    public void forget(String consumer) {
        jdbc.sql("DELETE FROM consumer_position WHERE consumer = :consumer")
                .param("consumer", consumer)
                .update();
    }
}
