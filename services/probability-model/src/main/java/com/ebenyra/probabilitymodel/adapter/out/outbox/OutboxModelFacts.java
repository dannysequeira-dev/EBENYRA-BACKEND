package com.ebenyra.probabilitymodel.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.probabilitymodel.application.port.ModelFacts;
import com.ebenyra.probabilitymodel.domain.ModelVersion;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The versioned facts of S11. They name the version and its hash, never its scenarios. */
@Component
public class OutboxModelFacts implements ModelFacts {

    private final OutboxWriter outbox;

    public OutboxModelFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void approved(Scope scope, ModelVersion version) {
        append(scope, "ModelVersionApproved", version);
    }

    @Override
    public void retired(Scope scope, ModelVersion version) {
        append(scope, "ModelVersionRetired", version);
    }

    private void append(Scope scope, String type, ModelVersion version) {
        outbox.append(
                scope,
                type,
                "ModelVersion",
                version.id(),
                version.revision(),
                Map.of(
                        "modelId",
                        version.modelId().toString(),
                        "version",
                        version.number(),
                        "eventId",
                        version.coverage().eventId().toString(),
                        "eventRevision",
                        version.coverage().eventRevision(),
                        "artifactHash",
                        version.artifactHash()));
    }
}
