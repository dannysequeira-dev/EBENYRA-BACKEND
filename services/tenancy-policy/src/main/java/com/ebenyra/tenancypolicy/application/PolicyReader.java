package com.ebenyra.tenancypolicy.application;

import com.ebenyra.tenancypolicy.application.port.Policies;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.EffectivePolicy;
import com.ebenyra.tenancypolicy.domain.Level;
import com.ebenyra.tenancypolicy.domain.PolicyResolution;
import com.ebenyra.tenancypolicy.domain.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;

/** Which bundles govern a book at an instant, and what they resolve to. */
public class PolicyReader {

    private final Policies policies;
    private final Records records;

    public PolicyReader(Policies policies, Records records) {
        this.policies = policies;
        this.records = records;
    }

    /** In lock order: by level, then identifier. */
    List<BundleRef> bundles(UUID tenantId, UUID bookId, UUID brandId, Instant at) {
        List<BundleRef> bundles = new ArrayList<>();
        bundles.add(BundleRef.platform());
        records.jurisdictionAt(bookId, at).ifPresent(code -> bundles.add(new BundleRef(Level.JURISDICTION, code)));
        bundles.add(BundleRef.of(Level.TENANT, tenantId));
        records.operatorAt(bookId, at).ifPresent(id -> bundles.add(BundleRef.of(Level.OPERATOR, id)));
        bundles.add(BundleRef.of(Level.BOOK, bookId));
        if (brandId != null) {
            bundles.add(BundleRef.of(Level.BRAND, brandId));
        }
        return bundles;
    }

    /** What the bundles resolve to at an instant, from a timeline that was read once for many books. */
    static EffectivePolicy resolve(
            Map<String, NavigableMap<Instant, List<Statement>>> timeline, List<BundleRef> bundles, Instant at) {
        List<Statement> statements = new ArrayList<>();
        for (BundleRef bundle : bundles) {
            var live = timeline.get(bundle.key());
            var inForce = live == null ? null : live.floorEntry(at);
            if (inForce != null) {
                statements.addAll(inForce.getValue());
            }
        }
        return PolicyResolution.resolve(statements);
    }

    Map<String, NavigableMap<Instant, List<Statement>>> timeline(List<String> bundleKeys, Instant now) {
        Map<String, NavigableMap<Instant, List<Statement>>> timeline = new HashMap<>();
        policies.timeline(bundleKeys, now)
                .forEach(timed -> timeline.computeIfAbsent(timed.statement().bundle(), key -> new TreeMap<>())
                        .computeIfAbsent(timed.from(), from -> new ArrayList<>())
                        .add(timed.statement()));
        return timeline;
    }

    /** The bundles of a book whose operator and jurisdiction are known, in lock order. */
    static List<BundleRef> bundles(UUID tenantId, UUID bookId, String jurisdiction, UUID operatorId) {
        List<BundleRef> bundles = new ArrayList<>();
        bundles.add(BundleRef.platform());
        if (jurisdiction != null) {
            bundles.add(new BundleRef(Level.JURISDICTION, jurisdiction));
        }
        bundles.add(BundleRef.of(Level.TENANT, tenantId));
        if (operatorId != null) {
            bundles.add(BundleRef.of(Level.OPERATOR, operatorId));
        }
        bundles.add(BundleRef.of(Level.BOOK, bookId));
        return bundles;
    }

    EffectivePolicy resolve(List<BundleRef> bundles, Instant at) {
        return PolicyResolution.resolve(
                policies.statements(bundles.stream().map(BundleRef::key).toList(), at));
    }

    EffectivePolicy effective(UUID tenantId, UUID bookId, UUID brandId, Instant at) {
        return resolve(bundles(tenantId, bookId, brandId, at), at);
    }
}
