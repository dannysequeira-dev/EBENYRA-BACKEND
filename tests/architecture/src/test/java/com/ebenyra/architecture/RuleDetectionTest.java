package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Controlled violations. A rule that cannot fail proves nothing, so each rule is run against code
 * that breaks it and must name the offender, and against a compliant service that it must accept.
 */
class RuleDetectionTest {

    private static final String FIXTURES = "com.ebenyra.archfixtures";
    private static final String VIOLATIONS = FIXTURES + ".violations.";
    private static final String COMPLIANT = FIXTURES + ".compliant";

    private static JavaClasses classesOf(String root) {
        JavaClasses classes = new ClassFileImporter().importPackages(root);
        assertThat(classes).as("fixtures under %s", root).isNotEmpty();
        return classes;
    }

    private static Arguments violation(String name, ArchRule rule, String fixture, String offender) {
        return Arguments.of(name, rule, VIOLATIONS + fixture, offender);
    }

    static Stream<Arguments> violations() {
        String alpha = VIOLATIONS + "crossservice.alpha";
        String beta = VIOLATIONS + "crossservice.beta";
        return Stream.of(
                violation(
                        "class that no service or library owns",
                        ArchitectureRules.everyClassHasAnOwner(
                                VIOLATIONS + "unowned", List.of(VIOLATIONS + "unowned.known")),
                        "unowned",
                        "SharedDomain"),
                violation(
                        "entry point declares a bean",
                        ArchitectureRules.theEntryPointOnlyStarts(VIOLATIONS + "entrypoint"),
                        "entrypoint",
                        "declares repair"),
                violation(
                        "composition root calls a port of its service",
                        ArchitectureRules.theCompositionRootOnlyWires(VIOLATIONS + "configusecase"),
                        "configusecase",
                        "SeedingWiring"),
                violation(
                        "adapter of a lookalike port package",
                        ArchitectureRules.outboundAdaptersImplementPorts(VIOLATIONS + "portsplural"),
                        "portsplural",
                        "PluralStoreAdapter implements no port"),
                violation(
                        "application writes files",
                        ArchitectureRules.applicationDependsOnNoAdapterOrFramework(VIOLATIONS + "applicationfiles"),
                        "applicationfiles",
                        "FileWritingUseCase"),
                violation(
                        "domain reaches method handles",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domaininvoke"),
                        "domaininvoke",
                        "ReflectingRule"),
                violation(
                        "remote adapter without a transaction check",
                        ArchitectureRules.remoteAdaptersRefuseOpenTransactions(VIOLATIONS + "unguardedremote"),
                        "unguardedremote",
                        "UnguardedClient calls a remote system"),
                violation(
                        "shared mechanism calls a remote system inside a transaction",
                        ArchitectureRules.sharedRemoteMechanismsRefuseOpenTransactions(VIOLATIONS + "sharedremote"),
                        "sharedremote",
                        "UnguardedSharedClient calls a remote system"),
                violation(
                        "domain decides admission",
                        ArchitectureRules.admissionIsNotDecidedInTheDomain(VIOLATIONS + "domainadmission"),
                        "domainadmission",
                        "AdmittingRule"),
                violation(
                        "domain uses a type nested in a technical port",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "nestedport"),
                        "nestedport",
                        "NestedPortRule"),
                violation(
                        "composition root opens a transaction",
                        ArchitectureRules.theCompositionRootOnlyWires(VIOLATIONS + "configtransaction"),
                        "configtransaction",
                        "TransactingWiring"),
                violation(
                        "composition root refers to a transaction method",
                        ArchitectureRules.theCompositionRootOnlyWires(VIOLATIONS + "configreference"),
                        "configreference",
                        "ReferencingWiring"),
                violation(
                        "composition root opens a connection",
                        ArchitectureRules.theCompositionRootOnlyWires(VIOLATIONS + "configsocket"),
                        "configsocket",
                        "ConnectingWiring"),
                violation(
                        "port also implemented by the composition root",
                        ArchitectureRules.declaredPortsAreImplemented(
                                VIOLATIONS + "wiredtwice",
                                new ClassFileImporter().importPackages(VIOLATIONS + "wiredtwice")),
                        "wiredtwice",
                        "SecondStoreInWiring"),
                violation(
                        "domain reads files",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainfiles"),
                        "domainfiles",
                        "FileReadingRule"),
                violation(
                        "domain uses a technical port",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainport"),
                        "domainport",
                        "TransactionalRule"),
                violation(
                        "controller publishes through shared code",
                        ArchitectureRules.inboundAdaptersOnlyCallUseCases(VIOLATIONS + "controlleroutbox"),
                        "controlleroutbox",
                        "PublishingEndpoint"),
                violation(
                        "controller receives through shared code",
                        ArchitectureRules.inboundAdaptersOnlyCallUseCases(VIOLATIONS + "controllerinbox"),
                        "controllerinbox",
                        "ReceivingEndpoint"),
                violation(
                        "hidden outbound adapter without a port",
                        ArchitectureRules.outboundAdaptersImplementPorts(VIOLATIONS + "hiddenadapter"),
                        "hiddenadapter",
                        "HiddenStore"),
                violation(
                        "adapter outside a kind package",
                        ArchitectureRules.everyClassBelongsToALayer(VIOLATIONS + "flatadapter"),
                        "flatadapter",
                        "FlatAdapter"),
                violation(
                        "composition root queries",
                        ArchitectureRules.theCompositionRootOnlyWires(VIOLATIONS + "configquery"),
                        "configquery",
                        "QueryingWiring"),
                violation(
                        "shared code owns balance rules",
                        ArchitectureRules.sharedCodeOwnsNoBusinessConcept(VIOLATIONS + "sharedbalance"),
                        "sharedbalance",
                        "BalanceRules"),
                violation(
                        "empty record placeholder",
                        ArchitectureRules.noPlaceholderTypes(VIOLATIONS + "emptyrecord"),
                        "emptyrecord",
                        "Nothing"),
                violation(
                        "port implemented only by the composition root",
                        ArchitectureRules.declaredPortsAreImplemented(
                                VIOLATIONS + "configport",
                                new ClassFileImporter().importPackages(VIOLATIONS + "configport")),
                        "configport",
                        "WiredStore"),
                violation(
                        "port that no use case needs",
                        ArchitectureRules.declaredPortsAreImplemented(
                                VIOLATIONS + "unusedport",
                                new ClassFileImporter().importPackages(VIOLATIONS + "unusedport")),
                        "unusedport",
                        "UnusedStore"),
                violation(
                        "domain imports Spring",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainframework"),
                        "domainframework",
                        "SpringAwareRule"),
                violation(
                        "domain imports JDBC",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainjdbc"),
                        "domainjdbc",
                        "QueryingRule"),
                violation(
                        "domain imports Spring JDBC",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainspringjdbc"),
                        "domainspringjdbc",
                        "ClientRule"),
                violation(
                        "domain imports HTTP",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainhttp"),
                        "domainhttp",
                        "RemoteRule"),
                violation(
                        "domain depends on application",
                        ArchitectureRules.domainIsPure(VIOLATIONS + "domainoutward"),
                        "domainoutward",
                        "DependentRule"),
                violation(
                        "application names an adapter",
                        ArchitectureRules.applicationDependsOnNoAdapterOrFramework(VIOLATIONS + "appadapter"),
                        "appadapter",
                        "CouplingUseCase"),
                violation(
                        "only the composition root names adapters",
                        ArchitectureRules.onlyTheCompositionRootNamesAdapters(VIOLATIONS + "appadapter"),
                        "appadapter",
                        "CouplingUseCase"),
                violation(
                        "controller queries",
                        ArchitectureRules.inboundAdaptersOnlyCallUseCases(VIOLATIONS + "controllerlogic"),
                        "controllerlogic",
                        "QueryingEndpoint"),
                violation(
                        "controller calls an outbound port",
                        ArchitectureRules.inboundAdaptersOnlyCallUseCases(VIOLATIONS + "controllerport"),
                        "controllerport",
                        "PortEndpoint"),
                violation(
                        "adapter depends on adapter",
                        ArchitectureRules.adapterKindsAreIndependent(VIOLATIONS + "adaptercoupling"),
                        "adaptercoupling",
                        "CachingEndpoint"),
                violation(
                        "outbound adapter without a port",
                        ArchitectureRules.outboundAdaptersImplementPorts(VIOLATIONS + "noport"),
                        "noport",
                        "UndeclaredStore"),
                violation(
                        "port without an adapter",
                        ArchitectureRules.declaredPortsAreImplemented(
                                VIOLATIONS + "orphanport",
                                new ClassFileImporter().importPackages(VIOLATIONS + "orphanport")),
                        "orphanport",
                        "UnimplementedStore"),
                violation(
                        "class outside the layers",
                        ArchitectureRules.everyClassBelongsToALayer(VIOLATIONS + "unlayered"),
                        "unlayered",
                        "StrayHelper"),
                violation(
                        "package cycle",
                        ArchitectureRules.packagesAreFreeOfCycles(VIOLATIONS + "cycle"),
                        "cycle",
                        "Ping"),
                violation(
                        "service imports another service",
                        ArchitectureRules.servicesDoNotImportEachOther(alpha, List.of(alpha, beta)),
                        "crossservice",
                        "Borrowing"),
                violation(
                        "shared code depends on a service",
                        ArchitectureRules.sharedCodeDependsOnNoService(alpha, List.of(beta)),
                        "crossservice",
                        "Borrowing"),
                violation(
                        "library uses a framework",
                        ArchitectureRules.isFrameworkFree(VIOLATIONS + "domainframework"),
                        "domainframework",
                        "SpringAwareRule"),
                violation(
                        "shared code owns a business concept",
                        ArchitectureRules.sharedCodeOwnsNoBusinessConcept(VIOLATIONS + "sharedbusiness"),
                        "sharedbusiness",
                        "WalletBalanceRules"),
                violation(
                        "schedule reaches incident recovery",
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(VIOLATIONS + "schedulerecovery"),
                        "schedulerecovery",
                        "RecoveringSweep"),
                violation(
                        "domain verifies a lift",
                        ArchitectureRules.admissionIsNotDecidedInTheDomain(VIOLATIONS + "domainliftverifier"),
                        "domainliftverifier",
                        "LiftVerifier"),
                violation(
                        "schedule in a scheduling package reassert",
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(VIOLATIONS + "schedulingrecovery"),
                        "schedulingrecovery",
                        "ReassertingWorker"),
                violation(
                        "schedule reads recovery statements",
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(VIOLATIONS + "schedulingtrust"),
                        "schedulingtrust",
                        "StatementWorker"),
                violation(
                        "scheduler outside a scheduling package",
                        ArchitectureRules.schedulersLiveInSchedulingPackages(VIOLATIONS + "strayscheduler"),
                        "strayscheduler",
                        "SelfSchedulingEndpoint"),
                violation(
                        "verification code signs",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "initSign"),
                violation(
                        "verification code holds a private key",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "java.security.PrivateKey"),
                violation(
                        "verification code creates key pairs",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "java.security.KeyPairGenerator"),
                violation(
                        "verification code opens a key store",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "java.security.KeyStore"),
                violation(
                        "verification code encrypts",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "javax.crypto.Cipher"),
                violation(
                        "verification code reads the environment",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "getenv"),
                violation(
                        "verification code reads system properties",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "getProperty"),
                violation(
                        "verification code reads a property through a wrapper",
                        ArchitectureRules.holdsNoSecrets(VIOLATIONS + "secrettrust"),
                        "secrettrust",
                        "getBoolean"),
                violation(
                        "verification code reads files",
                        ArchitectureRules.reachesNoJdkEscape(VIOLATIONS + "escapingtrust"),
                        "escapingtrust",
                        "FileReadingVerifier"),
                violation(
                        "meta annotated scheduler outside a scheduling package",
                        ArchitectureRules.schedulersLiveInSchedulingPackages(VIOLATIONS + "metascheduler"),
                        "metascheduler",
                        "MetaScheduledEndpoint"),
                violation(
                        "schedule reaches a retry type of another package",
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(VIOLATIONS + "impostorretry"),
                        "impostorretry",
                        "ImpostorWorker"),
                violation(
                        "verification code chooses a charset",
                        ArchitectureRules.reachesNoJdkEscape(VIOLATIONS + "escapingcharset"),
                        "escapingcharset",
                        "CharsetChoosingVerifier"),
                violation(
                        "broker client outside the transport module",
                        ArchitectureRules.brokerClientsStayInTransport(
                                VIOLATIONS + "brokerclient", VIOLATIONS + "brokerclient.transport"),
                        "brokerclient",
                        "DirectPublisher"),
                violation(
                        "path exempted from authentication outside the live gateway",
                        ArchitectureRules.selfAuthenticatedPathsAreDeclaredOnlyBy(
                                VIOLATIONS + "openpath", VIOLATIONS + "openpath.gateway.."),
                        "openpath",
                        "SideDoor"),
                violation(
                        "edge authentication outside the API gateway",
                        ArchitectureRules.edgeAuthenticationIsUsedOnlyBy(
                                VIOLATIONS + "edgedoor", VIOLATIONS + "edgedoor.gateway.."),
                        "edgedoor",
                        "SecondDoor"),
                violation(
                        "authentication library outside S02",
                        ArchitectureRules.authenticationLibrariesStayIn(
                                VIOLATIONS + "authlibrary", VIOLATIONS + "authlibrary.identity.."),
                        "authlibrary",
                        "OwnPasswords"),
                violation(
                        "JOSE library outside S02 and the verifier",
                        ArchitectureRules.joseLibraryStaysIn(
                                VIOLATIONS + "joselibrary", VIOLATIONS + "joselibrary.identity.."),
                        "joselibrary",
                        "OwnSignatures"),
                violation(
                        "financial code takes a delegated context",
                        ArchitectureRules.takesNoDelegatedContext(VIOLATIONS + "financialcontext"),
                        "financialcontext",
                        "ContextTrustingTransfer"),
                violation(
                        "handler that compares no scope",
                        ArchitectureRules.contextHandlersCompareTheScope(VIOLATIONS + "uncheckedscope"),
                        "uncheckedscope",
                        "UncheckedHandler"),
                violation(
                        "placeholder type",
                        ArchitectureRules.noPlaceholderTypes(VIOLATIONS + "placeholder"),
                        "placeholder",
                        "Placeholder"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("violations")
    void everyRuleReportsItsControlledViolation(String name, ArchRule rule, String fixture, String offender) {
        EvaluationResult result = rule.evaluate(classesOf(fixture));

        assertThat(result.hasViolation()).as(name).isTrue();
        assertThat(result.getFailureReport().toString()).contains(offender);
    }

    @Test
    void everyLayerRuleAcceptsACompliantService() {
        JavaClasses compliant = classesOf(COMPLIANT);
        List.of(
                        ArchitectureRules.domainIsPure(COMPLIANT),
                        ArchitectureRules.admissionIsNotDecidedInTheDomain(COMPLIANT),
                        ArchitectureRules.applicationDependsOnNoAdapterOrFramework(COMPLIANT),
                        ArchitectureRules.inboundAdaptersOnlyCallUseCases(COMPLIANT),
                        ArchitectureRules.adapterKindsAreIndependent(COMPLIANT),
                        ArchitectureRules.onlyTheCompositionRootNamesAdapters(COMPLIANT),
                        ArchitectureRules.outboundAdaptersImplementPorts(COMPLIANT),
                        ArchitectureRules.declaredPortsAreImplemented(COMPLIANT, compliant),
                        ArchitectureRules.everyClassBelongsToALayer(COMPLIANT),
                        ArchitectureRules.theCompositionRootOnlyWires(COMPLIANT),
                        ArchitectureRules.packagesAreFreeOfCycles(COMPLIANT),
                        ArchitectureRules.noPlaceholderTypes(COMPLIANT),
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(
                                COMPLIANT, Set.of(COMPLIANT + ".application.SagaRecoveryService")),
                        ArchitectureRules.schedulersLiveInSchedulingPackages(COMPLIANT))
                .forEach(rule -> rule.check(compliant));
    }

    /** Spec 008, D008-6: the exemption is these types and no other with the name. */
    @Test
    void theOrdinarySagaRetryIsNamedByItsFullNames() {
        assertThat(ArchitectureRules.ORDINARY_SAGA_RETRY)
                .containsExactlyInAnyOrder(
                        "com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService",
                        "com.ebenyra.transactions.domain.service.services.SagaRecoveryServiceImpl");
    }

    @Test
    void aCompiledClassOutsideThePackageOfItsModuleIsReported(@TempDir Path classes) throws IOException {
        Path own = Files.createDirectories(classes.resolve("com/example/application"));
        Path foreign = Files.createDirectories(classes.resolve("com/example/dataaccess"));
        Files.writeString(own.resolve("Own.class"), "");
        Files.writeString(classes.resolve("com/example/application.yaml"), "");
        assertThat(SourceTree.classesOutside(classes, Path.of("com/example/application")))
                .isEmpty();

        Files.writeString(foreign.resolve("Foreign.class"), "");

        assertThat(SourceTree.classesOutside(classes, Path.of("com/example/application")))
                .containsExactly(foreign.resolve("Foreign.class"));
    }

    @Test
    void verificationWithPublicKeysAndCharsetsIsAccepted() {
        String root = FIXTURES + ".sharedcompliant";
        JavaClasses verifying = classesOf(root);
        ArchitectureRules.holdsNoSecrets(root).check(verifying);
        ArchitectureRules.reachesNoJdkEscape(root).check(verifying);
    }

    @Test
    void anEmptyOrDecorativePackageIsReported(@TempDir Path root) throws IOException {
        Path empty = Files.createDirectories(root.resolve("com/example/domain"));
        Path decorated = Files.createDirectories(root.resolve("com/example/application"));
        Files.writeString(decorated.resolve("package-info.java"), "package com.example.application;");
        Path occupied = Files.createDirectories(root.resolve("com/example/adapter"));
        Files.writeString(occupied.resolve("Real.java"), "package com.example.adapter; class Real {}");

        assertThat(SourceTree.emptyPackages(root)).containsExactlyInAnyOrder(empty, decorated);
    }
}
