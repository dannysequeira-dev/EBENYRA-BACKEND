package com.ebenyra.probabilitymodel.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.probabilitymodel.domain.Model;
import com.ebenyra.probabilitymodel.domain.ModelVersion;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The models of one scope and their history. Every read is limited to the scope. */
public interface ModelStore {

    /** One step of a version, as it is kept for audit. */
    record Entry(long revision, String action, String actor, String reason, Instant at) {}

    void insert(Scope scope, Model model, String actor);

    /** The model, locked until the transaction ends. */
    Optional<Model> lock(Scope scope, UUID modelId);

    void advance(Scope scope, Model model);

    void insert(Scope scope, ModelVersion version);

    Optional<ModelVersion> find(Scope scope, UUID modelId, int number);

    /** The numbers of the approved versions of a model, the newest first. */
    List<Integer> approved(Scope scope, UUID modelId);

    /** The version, locked until the transaction ends. */
    Optional<ModelVersion> lock(Scope scope, UUID modelId, int number);

    void move(Scope scope, ModelVersion version);

    void record(ModelVersion version, String action, String actor, String reason);

    List<Entry> history(UUID versionId, long afterRevision, int limit);
}
