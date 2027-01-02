package com.ebenyra.identity.adapter.out.persistence;

import com.ebenyra.identity.application.port.DirectoryWitness;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcDirectoryWitness implements DirectoryWitness {

    private final JdbcClient db;

    public JdbcDirectoryWitness(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Optional<Mark> read() {
        return db.sql("SELECT epoch, position, digest FROM directory_witness WHERE id = 1")
                .query((row, index) -> new Mark(row.getLong("epoch"), row.getLong("position"), row.getString("digest")))
                .optional();
    }

    @Override
    public void save(Mark mark) {
        db.sql("INSERT INTO directory_witness (id, epoch, position, digest) VALUES (1, ?, ?, ?) "
                        + "ON CONFLICT (id) DO UPDATE SET epoch = excluded.epoch, position = excluded.position, "
                        + "digest = excluded.digest")
                .params(mark.epoch(), mark.position(), mark.digest())
                .update();
    }
}
