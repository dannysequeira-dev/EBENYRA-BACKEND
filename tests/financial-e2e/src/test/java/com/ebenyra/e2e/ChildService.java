package com.ebenyra.e2e;

import com.ebenyra.ledger.container.LedgerApplication;
import com.ebenyra.transactions.container.TransactionsApplication;
import com.ebenyra.wallet.container.WalletApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * The main class of a service that runs as its own operating system process, so that a test can kill
 * it without warning. Test code only: like the harness, it admits intents with the synthetic guard.
 */
final class ChildService {

    static final String READY = "EBENYRA_CHILD_READY ";
    /** The shutdown hook writes this file, so its absence proves that no hook ran. */
    static final String MARKER_PROPERTY = "ebenyra.child.marker";

    private ChildService() {}

    public static void main(String[] args) {
        SpringApplicationBuilder builder = switch (args[0]) {
            case "transactions" -> TransactionsApplication.builder().sources(SyntheticGuard.class);
            case "wallet" -> WalletApplication.builder();
            case "ledger" -> LedgerApplication.builder();
            default -> throw new IllegalArgumentException(args[0]);
        };
        Path marker = Path.of(System.getProperty(MARKER_PROPERTY));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                Files.writeString(marker, "shut down");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }));
        ApplicationListener<ApplicationReadyEvent> ready = event -> LoggerFactory.getLogger(ChildService.class)
                .info(READY + event.getApplicationContext().getEnvironment().getProperty("local.server.port") + ";");
        builder.listeners(ready);
        builder.run(Arrays.copyOfRange(args, 1, args.length));
    }
}
