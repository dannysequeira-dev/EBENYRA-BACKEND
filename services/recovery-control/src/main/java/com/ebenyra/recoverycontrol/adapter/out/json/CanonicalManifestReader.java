package com.ebenyra.recoverycontrol.adapter.out.json;

import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Picks the fields out of the JSON. It may tolerate what it likes: the domain then renders the
 * manifest again and requires the same bytes.
 */
@Component
public class CanonicalManifestReader implements ManifestReader {

    /** A technical bound on the work that one submission can cause. */
    private static final int MAX_BYTES = 65_536;

    private final JsonMapper json;

    public CanonicalManifestReader(JsonMapper json) {
        this.json = json;
    }

    @Override
    public BackupManifest read(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw BackupManifest.malformed();
        }
        JsonNode root;
        try {
            root = json.readTree(bytes);
        } catch (JacksonException e) {
            throw BackupManifest.malformed();
        }
        if (!BackupManifest.FORMAT.equals(text(root, "format"))) {
            throw BackupManifest.malformed();
        }
        List<String> dumpOrder = new ArrayList<>();
        for (JsonNode name : list(root, "dumpOrder")) {
            dumpOrder.add(textOf(name));
        }
        List<BackupManifest.Database> databases = new ArrayList<>();
        for (JsonNode database : list(root, "databases")) {
            databases.add(database(database));
        }
        JsonNode consistency = field(root, "consistency");
        return new BackupManifest(
                        text(root, "environment"),
                        text(root, "deployment"),
                        text(root, "createdBy"),
                        dumpOrder,
                        databases,
                        new BackupManifest.Consistency(
                                text(consistency, "criterion"),
                                flag(consistency, "ownerOperationsCovered"),
                                number(consistency, "rollForwardObligations"),
                                text(consistency, "obligationsDigest")),
                        text(root, "verificationReportDigest"))
                .requireEncodedAs(bytes);
    }

    private static BackupManifest.Database database(JsonNode node) {
        return new BackupManifest.Database(
                text(node, "name"),
                text(node, "file"),
                text(node, "sha256"),
                text(node, "flyway"),
                number(node, "gateEpoch"),
                text(node, "gatePhase"),
                number(node, "watermark"),
                text(node, "walLsnBefore"),
                text(node, "walLsnAfter"),
                text(node, "tableFingerprint"));
    }

    private static JsonNode field(JsonNode node, String name) {
        JsonNode value = node == null ? null : node.get(name);
        if (value == null) {
            throw BackupManifest.malformed();
        }
        return value;
    }

    private static JsonNode list(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isArray()) {
            throw BackupManifest.malformed();
        }
        return value;
    }

    private static String text(JsonNode node, String name) {
        return textOf(field(node, name));
    }

    private static String textOf(JsonNode value) {
        if (!value.isString()) {
            throw BackupManifest.malformed();
        }
        return value.stringValue();
    }

    private static long number(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw BackupManifest.malformed();
        }
        return value.longValue();
    }

    private static boolean flag(JsonNode node, String name) {
        JsonNode value = field(node, name);
        if (!value.isBoolean()) {
            throw BackupManifest.malformed();
        }
        return value.booleanValue();
    }
}
