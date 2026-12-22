package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.PLAYER_ACCOUNT;
import static com.ebenyra.e2e.Kernel.SYNTHETIC_INTENT;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;

/**
 * Characterization of the wiring and of the telemetry of each service, compared with the files in {@code goldens/beans}
 * and {@code goldens/meters}. Bean names, filters, qualifiers and meter identifiers must survive a restructuring; no
 * package name appears in a document. A simple type name may change on purpose, with its golden.
 */
class ServiceInventoryCharacterizationIT {

    private final List<ConfigurableApplicationContext> reconciliations = new ArrayList<>();
    private final TestControlPlane control = TestControlPlane.shared();
    private Kernel kernel;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
        Databases.fresh("reconciliation");
    }

    @AfterEach
    void stopServices() {
        control.reachable(true);
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        reconciliations.forEach(ConfigurableApplicationContext::close);
        kernel.close();
    }

    private ConfigurableApplicationContext reconciliation(String... additional) {
        ConfigurableApplicationContext context = kernel.startReconciliation(additional);
        reconciliations.add(context);
        return context;
    }

    private String[] schedule() {
        return new String[] {
            "--ebenyra.reconciliation.schedule.enabled=true",
            "--ebenyra.reconciliation.schedule.scopes[0].tenant-id=" + kernel.tenant,
            "--ebenyra.reconciliation.schedule.scopes[0].book-id=" + kernel.book,
            // Long enough for the lease to be held, and one sweep only.
            "--ebenyra.reconciliation.schedule.initial-delay=3s",
            "--ebenyra.reconciliation.schedule.interval=1h"
        };
    }

    // ---- Beans ----

    private static boolean ours(Class<?> type) {
        return type != null
                && type.getName().startsWith("com.ebenyra.")
                && !type.getName().startsWith("com.ebenyra.e2e.");
    }

    private static String typeName(Class<?> type) {
        // A lambda has no name of its own, so it is stated by what it implements.
        return type.isSynthetic() || type.getName().contains("$$Lambda")
                ? Arrays.stream(type.getInterfaces()).map(Class::getSimpleName).collect(Collectors.joining("&"))
                : type.getSimpleName();
    }

    private static String describe(String name, ConfigurableListableBeanFactory factory) {
        BeanDefinition definition = factory.getBeanDefinition(name);
        Object instance = factory.getSingleton(name);
        Class<?> type = instance != null ? ClassUtils.getUserClass(instance) : factory.getType(name);
        Class<?> declaring =
                definition.getFactoryBeanName() == null ? null : factory.getType(definition.getFactoryBeanName());
        boolean filter = instance instanceof FilterRegistrationBean<?> registration
                && ours(registration.getFilter().getClass());
        if (type == null || !(ours(type) || ours(declaring) || filter)) {
            return null;
        }
        StringBuilder description = new StringBuilder(typeName(type));
        if (instance instanceof FilterRegistrationBean<?> registration) {
            description
                    .append(" of ")
                    .append(typeName(registration.getFilter().getClass()))
                    .append(" order ")
                    .append(registration.getOrder())
                    .append(" urls ")
                    .append(new TreeSet<>(registration.getUrlPatterns()));
        }
        if (definition.isPrimary()) {
            description.append(" primary");
        }
        if (definition.isLazyInit()) {
            description.append(" lazy");
        }
        if (!definition.isSingleton()) {
            description.append(" scope=").append(definition.getScope());
        }
        Annotation qualifier = factory.findAnnotationOnBean(name, Qualifier.class);
        if (qualifier != null) {
            description.append(" qualifier=").append(((Qualifier) qualifier).value());
        }
        return description.toString();
    }

    private static Map<String, String> beans(ConfigurableApplicationContext context) {
        ConfigurableListableBeanFactory factory = context.getBeanFactory();
        Map<String, String> found = new TreeMap<>();
        for (String name : factory.getBeanDefinitionNames()) {
            String description = describe(name, factory);
            if (description != null) {
                String stated = name.replaceAll("com\\.ebenyra\\.(?:[a-z0-9_]+\\.)*", "");
                assertThat(found.put(stated, description))
                        .as("two beans named " + stated)
                        .isNull();
            }
        }
        return found;
    }

    private static void document(String name, Object value) {
        Goldens golden = new Goldens(name);
        golden.add("inventory", value);
        golden.verify();
    }

    @Test
    void beanNamesQualifiersAndFilters() {
        kernel.transactions.close();
        // The artifact as it is shipped, without the stand-in guard of the tests.
        kernel.startTransactionsAsShipped();
        ConfigurableApplicationContext plain = reconciliation();
        ConfigurableApplicationContext scheduled = reconciliation(schedule());

        document("beans/wallet", beans(kernel.wallet));
        document("beans/ledger", beans(kernel.ledger));
        document("beans/transactions", beans(kernel.transactions));
        document("beans/reconciliation", beans(plain));
        document("beans/reconciliation-scheduled", beans(scheduled));
    }

    // ---- Meters ----

    private static List<String> meters(ConfigurableApplicationContext context) {
        return context.getBean(MeterRegistry.class).getMeters().stream()
                .map(Meter::getId)
                .filter(id -> id.getName().startsWith("ebenyra."))
                .map(id -> id.getName()
                        + id.getTags().stream().map(Tag::getKey).sorted().collect(Collectors.joining(",", "{", "}"))
                        + " " + id.getType()
                        + (id.getBaseUnit() == null ? "" : " " + id.getBaseUnit()))
                .distinct()
                .sorted()
                .toList();
    }

    private static void awaitMeter(ConfigurableApplicationContext context, String name) {
        Kernel.await(
                () -> context.getBean(MeterRegistry.class).find(name).meters().size(), count -> count > 0);
    }

    private Kernel.Response run(ConfigurableApplicationContext reconciliation) {
        return kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
    }

    private Map<String, Object> journal(UUID account) {
        return kernel.body(
                "postingKey",
                key(),
                "operationId",
                UUID.randomUUID(),
                "currency",
                "XTS",
                "intentHash",
                SYNTHETIC_INTENT,
                "lines",
                List.of(
                        Map.of(
                                "account",
                                "SYNTHETIC_FUNDING_CLEARING",
                                "accountRef",
                                "",
                                "side",
                                "D",
                                "amount",
                                "1.00"),
                        Map.of(
                                "account",
                                "PLAYER_CASH_LIABILITY",
                                "accountRef",
                                account.toString(),
                                "side",
                                "C",
                                "amount",
                                "1.00")));
    }

    @Test
    void meterNamesAndTagKeys() {
        kernel.transactions.close();
        kernel.startTransactions("--ebenyra.reservations.expiry.CASINO=3s");
        ConfigurableApplicationContext plain = reconciliation();
        ConfigurableApplicationContext scheduled = reconciliation(schedule());
        UUID wallet = kernel.fundedWallet("100.00");

        // Finished operations, succeeded and rejected.
        assertThat(kernel.reserve(CASINO, wallet, "CASINO", "9000.00", key()).text("status"))
                .isEqualTo("REJECTED");

        // A saga attempt that fails: the result of a step cannot be recorded.
        FaultProxy.Hold hold = kernel.ledgerLink.holdBeforeDelivery("/journals");
        String idempotencyKey = key();
        CompletableFuture<Kernel.Response> deposit =
                CompletableFuture.supplyAsync(() -> kernel.deposit(wallet, "1.00", idempotencyKey));
        hold.awaitArrival();
        UUID stuck;
        Databases.Lock lock = Databases.lock(
                "transactions",
                "SELECT 1 FROM money_operation WHERE idempotency_key = '" + idempotencyKey + "' FOR UPDATE");
        try {
            stuck = UUID.fromString(Databases.value(
                    "transactions", "SELECT id FROM money_operation WHERE idempotency_key = ?", idempotencyKey));
            hold.release();
            awaitMeter(kernel.transactions, "ebenyra.money.saga.failures");
        } finally {
            lock.close();
        }
        pending(deposit.join());
        kernel.awaitStatus(CASHIER, stuck, "SUCCEEDED");

        // An expiry that fails, and then succeeds.
        UUID expiring = kernel.reserved(wallet, "2.00");
        Databases.Lock expiryLock = Databases.lock(
                "transactions", "SELECT 1 FROM reservation WHERE reservation_id = '" + expiring + "' FOR UPDATE");
        try {
            awaitMeter(kernel.transactions, "ebenyra.reservations.expiry.failures");
        } finally {
            expiryLock.close();
        }
        awaitMeter(kernel.transactions, "ebenyra.reservations.expired");

        // A sweep of the schedule, a run that passes or not, and a discrepancy.
        awaitMeter(scheduled, "ebenyra.reconciliation.sweeps");
        awaitMeter(scheduled, "ebenyra.reconciliation.sweep.duration");
        awaitMeter(scheduled, "ebenyra.reconciliation.sweep.scopes");
        assertThat(kernel.post(Kernel.url(kernel.ledger), TRANSACTIONS, "/internal/v1/journals", journal(wallet))
                        .status())
                .isEqualTo(200);
        assertThat(run(plain).body().get("status").asString()).isEqualTo("DISCREPANCIES");

        // A refusal for the fence in every service.
        control.reachable(false);
        RestoreScenario.pause(4_500);
        assertThat(kernel.post(
                                Kernel.url(kernel.wallet),
                                PLAYER_ACCOUNT,
                                "/internal/v1/wallets",
                                kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS"))
                        .status())
                .isEqualTo(503);
        assertThat(kernel.post(Kernel.url(kernel.ledger), TRANSACTIONS, "/internal/v1/journals", journal(wallet))
                        .status())
                .isEqualTo(503);
        assertThat(kernel.deposit(wallet, "1.00", key()).status()).isEqualTo(503);
        assertThat(run(plain).status()).isEqualTo(503);
        assertThat(run(scheduled).status()).isEqualTo(503);
        control.reachable(true);

        document("meters/wallet", meters(kernel.wallet));
        document("meters/ledger", meters(kernel.ledger));
        document("meters/transactions", meters(kernel.transactions));
        document("meters/reconciliation", meters(plain));
        document("meters/reconciliation-scheduled", meters(scheduled));
    }
}
