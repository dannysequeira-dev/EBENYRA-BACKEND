package com.ebenyra.identity.application.port;

import java.util.Optional;

/** What S02 last read of the directory, kept over restarts (ADR-032, the witness of the S01 chain). */
public interface DirectoryWitness {

    record Mark(long epoch, long position, String digest) {}

    Optional<Mark> read();

    void save(Mark mark);

    /** Keeps nothing: for a directory that lives as long as its process. */
    DirectoryWitness NONE = new DirectoryWitness() {
        @Override
        public Optional<Mark> read() {
            return Optional.empty();
        }

        @Override
        public void save(Mark mark) {
            // nothing is kept
        }
    };
}
