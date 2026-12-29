package com.ebenyra.pricingengine.domain.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.MarketRequest;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.SelectionInput;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.Strategy;
import com.ebenyra.pricingengine.domain.service.dto.message.ModelSnapshot;
import com.ebenyra.pricingengine.domain.service.dto.message.PinnedMarket;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PolicyRepository;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PriceRepository;
import com.ebenyra.pricingengine.domain.service.ports.output.Fixtures;
import com.ebenyra.pricingengine.domain.service.ports.output.ModelSnapshots;
import com.ebenyra.pricingengine.domain.service.ports.output.message.PriceFacts;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Families of lines through the service, with its owners held in memory. */
class FamilyPricingTest {

    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID HOME = UUID.randomUUID();
    private static final UUID AWAY = UUID.randomUUID();
    private static final UUID TOTALS = UUID.randomUUID();
    private static final UUID SPREADS = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());

    private final Map<UUID, PinnedMarket> markets = new HashMap<>();
    private final Memory prices = new Memory();
    private Instant now = Instant.parse("2026-12-27T12:00:00Z");
    private PolicyView policy = policy(1);
    private int revision = 1;
    private int modelled = 1;
    private static final UUID OTHER_MODEL = UUID.randomUUID();
    private int approvals;

    private final PricingServiceImpl service = new PricingServiceImpl(
            prices,
            new PolicyRepository() {
                @Override
                public Optional<PolicyView> current(Scope scope) {
                    return Optional.of(policy);
                }

                @Override
                public boolean append(Scope scope, PolicyView next, String actor, String reason) {
                    throw new UnsupportedOperationException();
                }
            },
            (tenant, book, id) -> Optional.ofNullable(markets.get(id)),
            new ModelSnapshots() {
                @Override
                public int covering(UUID tenant, UUID book, UUID id, int eventRevision) {
                    if (eventRevision != modelled) {
                        throw Problem.conflict("COVERAGE_MISMATCH", "No version covers this revision");
                    }
                    // Another version is approved between any two questions.
                    return ++approvals;
                }

                @Override
                public ModelSnapshot require(UUID tenant, UUID book, UUID id, int version, int eventRevision) {
                    return id.equals(OTHER_MODEL) ? modelOf("b") : model();
                }
            },
            (tenant, book, event) -> Optional.of(new Fixtures.Fixture(revision, Instant.parse("2026-12-27T11:00:00Z"))),
            new PriceFacts() {
                @Override
                public void calculated(Scope scope, PriceBatch batch, List<UUID> generationMarkets) {}

                @Override
                public void rejected(Scope scope, UUID id, UUID profile, String key, UUID market, String code) {}

                @Override
                public void policyChanged(Scope scope, long version) {}
            },
            new Direct(),
            new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return now;
                }
            });

    private final UUID main = total("2.5");
    private final UUID higher = total("2.75");

    @Test
    void aCarriedMainIsReadFromItsPriceSoThatBothSidesStayInOrder() {
        calculate(modelled(main, 0));

        var generation = calculate(carried(main, 1), derived(higher, 0, main));

        assertThat(generation.refused()).isEmpty();
        // Under is easier to win at 2.75 and pays no more; over is harder and pays no less.
        assertThat(net(generation, higher, "UNDER")).isLessThanOrEqualTo(net(generation, main, "UNDER"));
        assertThat(net(generation, higher, "OVER")).isGreaterThanOrEqualTo(net(generation, main, "OVER"));
    }

    @Test
    void aDerivedPriceIsCarriedOnlyWithTheMainLineThatShapedIt() {
        calculate(manual(main, 0, "-110", "-110"), derived(higher, 0, main));

        var changed = calculate(manual(main, 1, "-130", "+100"), carried(higher, 1));
        assertThat(changed.refused()).containsExactly(new Generation.Refused(higher, "STALE_PRICE"));
        assertThatThrownBy(() -> calculate(carried(higher, 1))).hasFieldOrPropertyWithValue("code", "STALE_PRICE");
    }

    @Test
    void aFamilyIsCarriedAgainAndAgainAndADerivedPriceIsNoMainLine() {
        calculate(manual(main, 0, "-110", "-110"), derived(higher, 0, main));

        calculate(carried(main, 1), carried(higher, 1));
        var again = calculate(carried(main, 2), carried(higher, 2));

        assertThat(again.refused()).isEmpty();
        assertThat(batch(again, higher).calibration().mainVersion()).isEqualTo(3);

        UUID third = total("3.5");
        var fromDerived = calculate(carried(main, 3), carried(higher, 3), derived(third, 0, higher));
        assertThat(fromDerived.refused()).containsExactly(new Generation.Refused(third, "DERIVED_MAIN"));
        // Without its own main line nothing of it can be written.
        assertThatThrownBy(() -> calculate(carried(higher, 4), derived(third, 0, higher)))
                .isInstanceOf(Problem.class);
    }

    @Test
    void aCarriedPriceNeverCrossesAPolicyChangeOrItsOwnExpiry() {
        calculate(manual(main, 0, "-110", "-110"), derived(higher, 0, main));
        policy = policy(2);

        assertThatThrownBy(() -> calculate(carried(main, 1), carried(higher, 1)))
                .hasFieldOrPropertyWithValue("code", "POLICY_CHANGED");

        policy = policy(1);
        now = now.plusSeconds(301);
        assertThatThrownBy(() -> calculate(carried(main, 1))).hasFieldOrPropertyWithValue("code", "STALE_PRICE");
        assertThatThrownBy(() -> calculate(carried(total("4.5"), 0)))
                .hasFieldOrPropertyWithValue("code", "NO_CURRENT_PRICE");
    }

    @Test
    void aSpreadThatNamesTheAwaySideIsTurnedToTheHomeSide() {
        UUID near = spread("0.5");
        UUID far = spread("1.5");

        var generation = calculate(spreadAt(near, 0), spreadLine(far, 0, near));

        assertThat(generation.refused()).isEmpty();
        // Away gets one and a half goals instead of a half: easier for away, so it pays less.
        assertThat(net(generation, far, "AWAY")).isLessThan(net(generation, near, "AWAY"));
        assertThat(net(generation, far, "HOME")).isGreaterThan(net(generation, near, "HOME"));
    }

    @Test
    void afterTheFixtureChangesOnlyAModelOfTheNewRevisionPricesIt() {
        calculate(manual(main, 0, "-110", "-110"), derived(higher, 0, main));
        revision = 2;

        // The model of the earlier revision is stale, and no price of it is carried.
        assertThatThrownBy(() -> calculate(modelled(main, 1))).hasFieldOrPropertyWithValue("code", "COVERAGE_MISMATCH");
        assertThatThrownBy(() -> calculate(carried(main, 1)))
                .hasFieldOrPropertyWithValue("code", "EVENT_REVISION_CHANGED");
        var stated = calculate(manual(main, 1, "-110", "-110"), derived(higher, 1, main));
        assertThat(stated.refused()).containsExactly(new Generation.Refused(higher, "COVERAGE_MISMATCH"));

        modelled = 2;
        var live = calculate(manual(main, 2, "-110", "-110"), derived(higher, 1, main));
        assertThat(live.refused()).isEmpty();
        assertThat(live.batches()).allMatch(batch -> batch.pricedEventRevision() == 2);
    }

    @Test
    void aPriceStatedBeforeTheStatusChangedIsRefused() {
        revision = 2;
        var stale = manual(main, 0, "-110", "-110");
        var early = new MarketRequest(
                stale.marketId(),
                stale.marketRevision(),
                stale.strategy(),
                stale.selections(),
                stale.expectedVersion(),
                null,
                null,
                stale.source(),
                Instant.parse("2026-12-27T10:59:59Z"),
                null,
                null,
                null);

        assertThatThrownBy(() -> calculate(early))
                .hasFieldOrPropertyWithValue("code", "REFERENCE_BEFORE_STATUS_CHANGE");
    }

    @Test
    void aDerivedLineThatNamesNoVersionTakesTheOneThatCoversTheFixture() {
        var line = derived(higher, 0, main);
        var unversioned = new MarketRequest(
                line.marketId(),
                line.marketRevision(),
                line.strategy(),
                line.selections(),
                line.expectedVersion(),
                line.modelId(),
                null,
                null,
                null,
                null,
                null,
                line.mainMarketId());

        var generation = calculate(manual(main, 0, "-110", "-110"), unversioned);

        assertThat(generation.refused()).isEmpty();
        assertThat(batch(generation, higher).modelVersion()).isEqualTo(1);
    }

    @Test
    void eachFamilyIsPricedFromItsOwnModelAndOneVersionOfIt() {
        UUID spreadMain = spread("0");
        UUID spreadOther = spread("0.25");
        var first = versionless(derived(higher, 0, main), MODEL);
        var other = versionless(spreadLine(spreadOther, 0, spreadMain), OTHER_MODEL);
        var third = versionless(derived(total("2.25"), 0, main), MODEL);

        var generation = calculate(manual(main, 0, "-110", "-110"), spreadAt(spreadMain, 0), first, other, third);

        assertThat(generation.refused()).isEmpty();
        assertThat(batch(generation, higher).artifactHash()).isEqualTo("a".repeat(64));
        assertThat(batch(generation, spreadOther).artifactHash()).isEqualTo("b".repeat(64));
        assertThat(batch(generation, third.marketId()).modelVersion())
                .isEqualTo(batch(generation, higher).modelVersion());
        // The same lines under the first model have another price, so the second one really shaped these.
        UUID again = spread("0");
        UUID line = spread("0.25");
        var underFirst = calculate(spreadAt(again, 0), versionless(spreadLine(line, 0, again), MODEL));
        assertThat(net(underFirst, line, "HOME")).isNotEqualTo(net(generation, spreadOther, "HOME"));
    }

    @Test
    void theLinesOfOneFamilyNameOneModel() {
        UUID second = total("3.5");

        var generation = calculate(
                manual(main, 0, "-110", "-110"),
                versionless(derived(higher, 0, main), MODEL),
                versionless(derived(second, 0, main), OTHER_MODEL));

        assertThat(generation.refused())
                .containsExactlyInAnyOrder(
                        new Generation.Refused(higher, "MIXED_MODELS"), new Generation.Refused(second, "MIXED_MODELS"));
    }

    private static MarketRequest versionless(MarketRequest line, UUID model) {
        return new MarketRequest(
                line.marketId(),
                line.marketRevision(),
                line.strategy(),
                line.selections(),
                line.expectedVersion(),
                model,
                null,
                null,
                null,
                null,
                null,
                line.mainMarketId());
    }

    private int keys;

    private Generation calculate(MarketRequest... requests) {
        Actor caller = new Actor() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public boolean has(String permission) {
                return true;
            }
        };
        return service.calculate(
                caller,
                SCOPE,
                new CalculatePrices(PROFILE, "key-" + ++keys, "test", policy.version(), List.of(requests)));
    }

    private static PriceBatch batch(Generation generation, UUID market) {
        return generation.batches().stream()
                .filter(batch -> batch.marketId().equals(market))
                .findFirst()
                .orElseThrow();
    }

    private static Rational net(Generation generation, UUID market, String role) {
        return batch(generation, market).selections().stream()
                .filter(selection -> selection.key().equals(role))
                .map(selection -> Rational.parse(selection.net()))
                .findFirst()
                .orElseThrow();
    }

    private static MarketRequest request(
            UUID market, Strategy strategy, int expected, String first, String second, UUID mainLine) {
        boolean spread = first.startsWith("SPREAD:");
        String one = spread ? "HOME" : "OVER";
        String two = spread ? "AWAY" : "UNDER";
        boolean modelled = strategy == Strategy.MODEL || strategy == Strategy.DERIVED;
        boolean stated = strategy == Strategy.MANUAL;
        return new MarketRequest(
                market,
                1,
                strategy,
                List.of(
                        new SelectionInput(one, stated ? first.replace("SPREAD:", "") : null),
                        new SelectionInput(two, stated ? second : null)),
                (long) expected,
                modelled ? MODEL : null,
                modelled ? 1 : null,
                stated ? "trader" : null,
                null,
                null,
                null,
                mainLine);
    }

    private static MarketRequest modelled(UUID market, int expected) {
        return request(market, Strategy.MODEL, expected, "", "", null);
    }

    private static MarketRequest manual(UUID market, int expected, String over, String under) {
        return request(market, Strategy.MANUAL, expected, over, under, null);
    }

    private static MarketRequest derived(UUID market, int expected, UUID mainLine) {
        return request(market, Strategy.DERIVED, expected, "", "", mainLine);
    }

    private static MarketRequest carried(UUID market, int expected) {
        return request(market, Strategy.CARRIED, expected, "", "", null);
    }

    private static MarketRequest spreadAt(UUID market, int expected) {
        return request(market, Strategy.MANUAL, expected, "SPREAD:-110", "-110", null);
    }

    private static MarketRequest spreadLine(UUID market, int expected, UUID mainLine) {
        return request(market, Strategy.DERIVED, expected, "SPREAD:", "", mainLine);
    }

    private UUID total(String line) {
        return market(
                TOTALS,
                List.of(new PinnedMarket.Specifier("line", "DECIMAL", line)),
                List.of(
                        new PinnedMarket.Selection("OVER", "OVER", null),
                        new PinnedMarket.Selection("UNDER", "UNDER", null)));
    }

    private UUID spread(String line) {
        return market(
                SPREADS,
                List.of(
                        new PinnedMarket.Specifier("line", "DECIMAL", line),
                        new PinnedMarket.Specifier("team", "SIDE", AWAY.toString())),
                List.of(
                        new PinnedMarket.Selection("HOME", null, HOME),
                        new PinnedMarket.Selection("AWAY", null, AWAY)));
    }

    private UUID market(
            UUID template, List<PinnedMarket.Specifier> specifiers, List<PinnedMarket.Selection> selections) {
        UUID id = UUID.randomUUID();
        markets.put(
                id, new PinnedMarket(id, "DEFINED", 1, EVENT, 1, "REGULATION", template, 1, specifiers, selections));
        return id;
    }

    /** Fifty in a hundred with two goals, two with three and forty-eight with four. */
    private ModelSnapshot modelOf(String hash) {
        ModelSnapshot base = model();
        return new ModelSnapshot(
                base.eventId(),
                base.eventRevision(),
                base.periodCode(),
                base.statisticCode(),
                base.homeParticipantId(),
                base.awayParticipantId(),
                base.validUntil(),
                hash.repeat(64),
                List.of(
                        new ModelSnapshot.Score(1, 1, 50),
                        new ModelSnapshot.Score(2, 1, 2),
                        new ModelSnapshot.Score(3, 1, 20),
                        new ModelSnapshot.Score(1, 3, 28)));
    }

    private ModelSnapshot model() {
        return new ModelSnapshot(
                EVENT,
                modelled,
                "REGULATION",
                "GOALS",
                HOME,
                AWAY,
                now.plusSeconds(3_600),
                "a".repeat(64),
                List.of(
                        new ModelSnapshot.Score(1, 1, 50),
                        new ModelSnapshot.Score(2, 1, 2),
                        new ModelSnapshot.Score(3, 1, 24),
                        new ModelSnapshot.Score(1, 3, 24)));
    }

    @Test
    void aDerivedLineOutsideTheCommercialLimitsIsRefusedByItselfAndTheMainLineStands() {
        policy = limited("101/1", "5/2");
        var tooHigh = calculate(manual(main, 0, "-110", "-110"), derived(higher, 0, main));
        assertThat(tooHigh.refused()).containsExactly(new Generation.Refused(higher, "LINE_LIMIT"));
        assertThat(tooHigh.batches()).extracting(PriceBatch::marketId).containsExactly(main);

        // The main line pays 21 for 11, just under the limit; the harder side of the higher line pays more.
        policy = limited("191/100", "100/1");
        var tooLong = calculate(manual(main, 1, "-110", "-110"), derived(higher, 0, main));
        assertThat(tooLong.refused()).containsExactly(new Generation.Refused(higher, "PRICE_LIMIT"));
        assertThat(tooLong.batches()).extracting(PriceBatch::marketId).containsExactly(main);
    }

    private static PolicyView limited(String maxFactor, String maxLine) {
        var base = policy(1);
        return new PolicyView(
                1L,
                "1/20",
                "0/1",
                "1/10",
                "101/100",
                maxFactor,
                "1/2",
                "3/20",
                300L,
                "synthetic-american/1",
                "DOWN",
                maxLine,
                List.of("MODEL", "MANUAL", "DERIVED", "CARRIED"),
                base.markets(),
                "1/4");
    }

    private static PolicyView policy(long version) {
        return new PolicyView(
                version,
                "1/20",
                "0/1",
                "1/10",
                "101/100",
                "101/1",
                "1/2",
                "3/20",
                300L,
                "synthetic-american/1",
                "DOWN",
                "100/1",
                List.of("MODEL", "MANUAL", "DERIVED", "CARRIED"),
                List.of(
                        new PolicyView.Mapping(TOTALS, 1, "TOTAL", "GOALS"),
                        new PolicyView.Mapping(SPREADS, 1, "SPREAD", "GOALS")),
                "1/4");
    }

    private static final class Memory implements PriceRepository {

        private final Map<String, Recorded> commands = new HashMap<>();
        private final Map<UUID, PriceBatch> current = new HashMap<>();

        @Override
        public boolean refuseKey(Scope scope, String key, String hash, String actor, String reason, Refusal refusal) {
            return commands.putIfAbsent(key, new Recorded(hash, null, refusal)) == null;
        }

        @Override
        public Optional<Recorded> recorded(Scope scope, String key) {
            return Optional.ofNullable(commands.get(key));
        }

        @Override
        public Optional<Generation> generation(Scope scope, UUID generationId) {
            return Optional.empty();
        }

        @Override
        public boolean record(Scope scope, String key, String hash, UUID generation, String actor, String reason) {
            return true;
        }

        @Override
        public Optional<PriceBatch> current(Scope scope, UUID profileId, UUID marketId) {
            return Optional.ofNullable(current.get(marketId));
        }

        @Override
        public boolean append(Scope scope, PriceBatch batch, long expectedVersion) {
            current.put(batch.marketId(), batch);
            return true;
        }

        @Override
        public Optional<PriceBatch> version(Scope scope, UUID profileId, UUID marketId, long version) {
            return Optional.empty();
        }

        @Override
        public List<PriceBatch> history(Scope scope, UUID profileId, UUID marketId, long after, int limit) {
            return List.of();
        }

        @Override
        public boolean refused(Scope scope, UUID id, String key, UUID market, String actor, String code) {
            return true;
        }
    }

    /** No database, so no transaction: what a refused calculation wrote stays, and no test here depends on it. */
    private static final class Direct implements UnitOfWork {

        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return required(work);
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    }
}
