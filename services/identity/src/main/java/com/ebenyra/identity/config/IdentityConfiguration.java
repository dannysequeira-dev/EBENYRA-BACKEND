package com.ebenyra.identity.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.adapter.in.web.Pace;
import com.ebenyra.identity.adapter.out.accounts.HttpPlayerAccounts;
import com.ebenyra.identity.adapter.out.blocklist.ResourceBlocklist;
import com.ebenyra.identity.adapter.out.crypto.AesSecretSealer;
import com.ebenyra.identity.adapter.out.crypto.Argon2PasswordHasher;
import com.ebenyra.identity.adapter.out.crypto.Ed25519AuthorityKeys;
import com.ebenyra.identity.adapter.out.crypto.Ed25519Signatures;
import com.ebenyra.identity.adapter.out.crypto.Es256ContextSigner;
import com.ebenyra.identity.adapter.out.crypto.HmacAttemptKeys;
import com.ebenyra.identity.adapter.out.crypto.HmacDecisionSeal;
import com.ebenyra.identity.adapter.out.crypto.Rfc6238Codes;
import com.ebenyra.identity.adapter.out.crypto.SecureSecrets;
import com.ebenyra.identity.adapter.out.directory.HttpDirectorySource;
import com.ebenyra.identity.adapter.out.directory.HttpSubjectSecuritySource;
import com.ebenyra.identity.adapter.out.mail.HttpMailer;
import com.ebenyra.identity.adapter.out.passkey.Webauthn4jVerifier;
import com.ebenyra.identity.adapter.out.persistence.JdbcAccess;
import com.ebenyra.identity.adapter.out.persistence.JdbcAttempts;
import com.ebenyra.identity.adapter.out.persistence.JdbcDirectoryWitness;
import com.ebenyra.identity.adapter.out.persistence.JdbcFactors;
import com.ebenyra.identity.adapter.out.persistence.JdbcFederation;
import com.ebenyra.identity.adapter.out.persistence.JdbcGovernance;
import com.ebenyra.identity.adapter.out.persistence.JdbcInvitations;
import com.ebenyra.identity.adapter.out.persistence.JdbcJournal;
import com.ebenyra.identity.adapter.out.persistence.JdbcNotices;
import com.ebenyra.identity.adapter.out.persistence.JdbcPasskeys;
import com.ebenyra.identity.adapter.out.persistence.JdbcSessions;
import com.ebenyra.identity.adapter.out.persistence.JdbcSubjects;
import com.ebenyra.identity.adapter.out.provider.OidcProvider;
import com.ebenyra.identity.application.Actors;
import com.ebenyra.identity.application.Administration;
import com.ebenyra.identity.application.Authorization;
import com.ebenyra.identity.application.Bootstrap;
import com.ebenyra.identity.application.Commanding;
import com.ebenyra.identity.application.Confirmations;
import com.ebenyra.identity.application.Containment;
import com.ebenyra.identity.application.Directory;
import com.ebenyra.identity.application.EdgeViews;
import com.ebenyra.identity.application.EpochGate;
import com.ebenyra.identity.application.Evaluations;
import com.ebenyra.identity.application.FactFeed;
import com.ebenyra.identity.application.FederatedSignIn;
import com.ebenyra.identity.application.Housekeeping;
import com.ebenyra.identity.application.InviterAuthority;
import com.ebenyra.identity.application.KeyPublication;
import com.ebenyra.identity.application.NoticeDispatcher;
import com.ebenyra.identity.application.Onboarding;
import com.ebenyra.identity.application.Openings;
import com.ebenyra.identity.application.Passkeys;
import com.ebenyra.identity.application.PasswordChecks;
import com.ebenyra.identity.application.Records;
import com.ebenyra.identity.application.Redemptions;
import com.ebenyra.identity.application.ResponseFloor;
import com.ebenyra.identity.application.Restoration;
import com.ebenyra.identity.application.SecondFactor;
import com.ebenyra.identity.application.SecurityFeeds;
import com.ebenyra.identity.application.SessionService;
import com.ebenyra.identity.application.SignIn;
import com.ebenyra.identity.application.SignInMethods;
import com.ebenyra.identity.application.StaffInvitations;
import com.ebenyra.identity.application.Staffing;
import com.ebenyra.identity.application.StandingAuthority;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.AuthorityKeys;
import com.ebenyra.identity.application.port.Blocklist;
import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.identity.application.port.DecisionSeal;
import com.ebenyra.identity.application.port.DirectorySource;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.IdentityProvider;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.OneTimeCodes;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.PasskeyVerifier;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.PlayerAccounts;
import com.ebenyra.identity.application.port.SecretSealer;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Signatures;
import com.ebenyra.identity.application.port.SubjectSecuritySource;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.infrastructure.platform.TransportProperties;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S02. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(IdentityProperties.class)
public class IdentityConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Subjects subjects(JdbcClient db) {
        return new JdbcSubjects(db);
    }

    @Bean
    Sessions sessions(JdbcClient db) {
        return new JdbcSessions(db);
    }

    @Bean
    Attempts attempts(JdbcClient db) {
        return new JdbcAttempts(db);
    }

    @Bean
    Journal journal(JdbcClient db, JsonMapper json) {
        return new JdbcJournal(db, json);
    }

    @Bean
    PasswordHasher passwordHasher(IdentityProperties properties) {
        IdentityProperties.Argon2 argon2 = properties.argon2();
        return new Argon2PasswordHasher(
                argon2.memoryKib(),
                argon2.iterations(),
                argon2.parallelism(),
                argon2.permits(),
                argon2.staffReserved(),
                argon2.maxWait());
    }

    @Bean
    Secrets secrets() {
        return new SecureSecrets();
    }

    @Bean
    Blocklist blocklist() {
        return new ResourceBlocklist();
    }

    @Bean
    Mailer mailer(IdentityProperties properties, TransportProperties transport) {
        requireTransport(properties, transport);
        return new HttpMailer(properties.mailUrl(), properties.mailToken());
    }

    @Bean
    DirectorySource directorySource(IdentityProperties properties, TransportProperties transport) {
        requireTransport(properties, transport);
        return new HttpDirectorySource(properties.tenancyUrl(), properties.tenancyToken());
    }

    @Bean
    Restoration restoration(
            UnitOfWork transaction,
            EpochGate epochs,
            Journal journal,
            Subjects subjects,
            Governance governance,
            Records records,
            TransportProperties transport,
            @Value("${ebenyra.identity.player-account-url:}") String playerAccountUrl,
            @Value("${ebenyra.identity.player-account-token:}") String playerAccountToken,
            AuthorityKeys authorityKeys,
            Invitations invitations,
            IdentityProperties properties,
            Clock clock) {
        requireTransport(properties, transport);
        requireTransport(playerAccountUrl, transport);
        // Every witness of S02 has to answer before a new epoch is imported.
        List<SubjectSecuritySource> witnesses = List.of(
                new HttpSubjectSecuritySource(
                        properties.tenancyUrl(), properties.tenancyToken(), "/internal/v1/tenancy/subject-security"),
                new HttpSubjectSecuritySource(
                        playerAccountUrl, playerAccountToken, "/internal/v1/player-accounts/subject-security"));
        return new Restoration(
                transaction,
                epochs,
                journal,
                subjects,
                governance,
                records,
                witnesses,
                authorityKeys,
                invitations,
                new Bootstrap.Settings(properties.environment(), properties.deployment()),
                clock);
    }

    private static void requireTransport(IdentityProperties properties, TransportProperties transport) {
        if (properties.usesPlainHttp() && !transport.insecureAllowed()) {
            throw new IllegalStateException("Plain HTTP to another service is for isolated sandboxes only");
        }
    }

    private static void requireTransport(String url, TransportProperties transport) {
        if (url.startsWith("http://") && !transport.insecureAllowed()) {
            throw new IllegalStateException("Plain HTTP to another service is for isolated sandboxes only");
        }
    }

    @Bean
    Directory directory(DirectorySource source, JdbcClient db, Clock clock, IdentityProperties properties) {
        return new Directory(
                source, clock, System::nanoTime, properties.directoryMaxAge(), new JdbcDirectoryWitness(db));
    }

    @Bean
    EpochGate epochGate(
            UnitOfWork transaction,
            Journal journal,
            Subjects subjects,
            Sessions sessions,
            Clock clock,
            IdentityProperties properties) {
        return new EpochGate(transaction, journal, subjects, sessions, clock, properties.securityEpochFloor());
    }

    @Bean
    Factors factors(JdbcClient db) {
        return new JdbcFactors(db);
    }

    @Bean
    Federation federation(JdbcClient db) {
        return new JdbcFederation(db);
    }

    @Bean
    Notices notices(JdbcClient db) {
        return new JdbcNotices(db);
    }

    @Bean
    OneTimeCodes oneTimeCodes() {
        return new Rfc6238Codes();
    }

    @Bean
    SecretSealer secretSealer(IdentityProperties properties) {
        return new AesSecretSealer(properties.factorKeys(), properties.factorKeyVersion());
    }

    @Bean
    AttemptKeys attemptKeys(IdentityProperties properties) {
        return new HmacAttemptKeys(properties.attemptSecret());
    }

    @Bean
    IdentityProvider identityProvider(IdentityProperties properties, TransportProperties transport) {
        requireTransport(properties, transport);
        var clients = properties.google().clients().entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> new OidcProvider.Client(
                                entry.getValue().id(), entry.getValue().secret())));
        return new OidcProvider(properties.google().issuer(), clients);
    }

    @Bean
    Limits limits(IdentityProperties properties) {
        IdentityProperties.Limit limit = properties.limits();
        return new Limits(
                limit.sourceFailures(),
                properties.limits().aggregateFailures(),
                limit.realmFailures(),
                limit.realmRequests());
    }

    @Bean
    Pace pace(IdentityProperties properties, PasswordHasher hasher) {
        return new Pace(new ResponseFloor(hasher, properties.minimumResponse()));
    }

    @Bean
    Records records(Journal journal, Clock clock) {
        return new Records(journal, clock);
    }

    @Bean
    PasswordChecks passwordChecks(
            UnitOfWork transaction,
            EpochGate epochs,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            AttemptKeys keys,
            PasswordHasher hasher,
            Limits limits,
            Clock clock) {
        return new PasswordChecks(transaction, epochs, subjects, sessions, attempts, keys, hasher, limits, clock);
    }

    @Bean
    SessionService sessionService(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Records records,
            Clock clock) {
        return new SessionService(transaction, epochs, directory, subjects, sessions, records, clock);
    }

    @Bean
    SecondFactor secondFactor(
            Factors factors,
            PasskeyStore passkeys,
            OneTimeCodes codes,
            SecretSealer sealer,
            Attempts attempts,
            AttemptKeys keys,
            Sessions sessions,
            Notices notices,
            Limits limits,
            Clock clock) {
        return new SecondFactor(factors, passkeys, codes, sealer, attempts, keys, sessions, notices, limits, clock);
    }

    @Bean
    Openings openings(
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Secrets secrets,
            SessionService sessionService,
            Records records,
            Clock clock) {
        return new Openings(subjects, sessions, factors, passkeys, secrets, sessionService, records, clock);
    }

    @Bean
    SignIn signIn(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            PasswordHasher hasher,
            Secrets secrets,
            Blocklist blocklist,
            Notices notices,
            PasswordChecks checks,
            SecondFactor secondFactor,
            Openings openings,
            SessionService sessionService,
            Records records,
            Clock clock,
            Redemptions redemptions) {
        return new SignIn(
                transaction,
                epochs,
                directory,
                subjects,
                sessions,
                attempts,
                hasher,
                secrets,
                blocklist,
                notices,
                checks,
                secondFactor,
                openings,
                sessionService,
                records,
                clock,
                redemptions);
    }

    @Bean
    SignInMethods signInMethods(
            SessionService sessionService,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            OneTimeCodes codes,
            SecretSealer sealer,
            Secrets secrets,
            SecondFactor secondFactor,
            Notices notices,
            Records records,
            Clock clock) {
        return new SignInMethods(
                sessionService,
                subjects,
                sessions,
                factors,
                passkeys,
                federation,
                codes,
                sealer,
                secrets,
                secondFactor,
                notices,
                records,
                clock);
    }

    @Bean
    FederatedSignIn federatedSignIn(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Federation federation,
            IdentityProvider provider,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            SecondFactor secondFactor,
            Openings openings,
            SessionService sessionService,
            Notices notices,
            Records records,
            Limits limits,
            Clock clock,
            IdentityProperties properties,
            Redemptions redemptions) {
        return new FederatedSignIn(
                transaction,
                epochs,
                directory,
                subjects,
                sessions,
                federation,
                provider,
                attempts,
                keys,
                secrets,
                secondFactor,
                openings,
                sessionService,
                notices,
                records,
                limits,
                clock,
                new FederatedSignIn.Settings(properties.google().redirectTemplate(), properties.termsVersion()),
                redemptions);
    }

    @Bean
    Containment containment(
            UnitOfWork transaction,
            EpochGate epochs,
            Subjects subjects,
            Sessions sessions,
            Notices notices,
            Records records,
            Attempts attempts,
            AttemptKeys keys,
            Clock clock,
            Governance governance,
            Staffing staffing,
            Invitations invitations) {
        return new Containment(
                transaction,
                epochs,
                subjects,
                sessions,
                notices,
                records,
                attempts,
                keys,
                clock,
                governance,
                staffing,
                invitations);
    }

    @Bean
    NoticeDispatcher noticeDispatcher(UnitOfWork transaction, Notices notices, Mailer mailer, Clock clock) {
        return new NoticeDispatcher(transaction, notices, mailer, clock);
    }

    @Bean
    Onboarding onboarding(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            PasswordHasher hasher,
            Secrets secrets,
            Blocklist blocklist,
            Mailer mailer,
            Records records,
            Notices notices,
            AttemptKeys keys,
            Limits limits,
            Clock clock,
            IdentityProperties properties,
            Redemptions redemptions) {
        return new Onboarding(
                transaction,
                epochs,
                directory,
                subjects,
                sessions,
                attempts,
                hasher,
                secrets,
                blocklist,
                mailer,
                records,
                notices,
                keys,
                limits,
                clock,
                properties.termsVersion(),
                redemptions);
    }

    @Bean
    Housekeeping housekeeping(
            UnitOfWork transaction,
            Attempts attempts,
            Sessions sessions,
            Subjects subjects,
            PasskeyStore passkeys,
            Invitations invitations,
            Clock clock) {
        return new Housekeeping(transaction, attempts, sessions, subjects, passkeys, invitations, clock);
    }

    @Bean
    PasskeyStore passkeyStore(JdbcClient db) {
        return new JdbcPasskeys(db);
    }

    @Bean
    PasskeyVerifier passkeyVerifier(IdentityProperties properties) {
        return new Webauthn4jVerifier(
                properties.webauthn().rpId(), properties.webauthn().origins());
    }

    @Bean
    Invitations invitations(JdbcClient db) {
        return new JdbcInvitations(db);
    }

    @Bean
    InviterAuthority inviterAuthority(Staffing staffing) {
        return new InviterAuthority(staffing);
    }

    @Bean
    AuthorityKeys authorityKeys(@Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        return new Ed25519AuthorityKeys(insecureAllowed);
    }

    @Bean
    Passkeys passkeys(
            UnitOfWork transaction,
            EpochGate epochs,
            SessionService sessionService,
            SignInMethods methods,
            Openings openings,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore store,
            PasskeyVerifier verifier,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            Records records,
            Clock clock,
            Redemptions redemptions,
            SecondFactor secondFactor) {
        return new Passkeys(
                transaction,
                epochs,
                sessionService,
                methods,
                openings,
                subjects,
                sessions,
                factors,
                store,
                verifier,
                attempts,
                keys,
                secrets,
                records,
                clock,
                redemptions,
                secondFactor);
    }

    @Bean
    StaffInvitations staffInvitations(
            UnitOfWork transaction,
            EpochGate epochs,
            SessionService sessionService,
            SignInMethods methods,
            Invitations invitations,
            InviterAuthority authority,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            OneTimeCodes codes,
            SecretSealer sealer,
            PasswordHasher hasher,
            Blocklist blocklist,
            Records records,
            Clock clock,
            Redemptions redemptions,
            Notices notices,
            Actors actors,
            Staffing staffing,
            Governance governance) {
        return new StaffInvitations(
                transaction,
                epochs,
                sessionService,
                methods,
                invitations,
                authority,
                subjects,
                sessions,
                factors,
                passkeys,
                federation,
                codes,
                sealer,
                hasher,
                blocklist,
                records,
                clock,
                redemptions,
                notices,
                actors,
                staffing,
                governance);
    }

    @Bean
    Bootstrap bootstrap(
            UnitOfWork transaction,
            EpochGate epochs,
            AuthorityKeys authorityKeys,
            Invitations invitations,
            Subjects subjects,
            Sessions sessions,
            Secrets secrets,
            Mailer mailer,
            Notices notices,
            Records records,
            Clock clock,
            IdentityProperties properties,
            Staffing staffing) {
        return new Bootstrap(
                transaction,
                epochs,
                authorityKeys,
                invitations,
                subjects,
                sessions,
                secrets,
                mailer,
                notices,
                records,
                clock,
                new Bootstrap.Settings(properties.environment(), properties.deployment()),
                staffing);
    }

    @Bean
    Redemptions redemptions(Attempts attempts, AttemptKeys keys, Limits limits, Clock clock) {
        return new Redemptions(attempts, keys, limits, clock);
    }

    @Bean
    FactFeed factFeed(UnitOfWork transaction, EpochGate epochs, Journal journal) {
        return new FactFeed(transaction, epochs, journal);
    }

    @Bean
    Confirmations confirmations(
            SessionService sessionService,
            SecondFactor secondFactor,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            Mailer mailer,
            Records records,
            Clock clock) {
        return new Confirmations(
                sessionService, secondFactor, subjects, sessions, attempts, keys, secrets, mailer, records, clock);
    }

    @Bean
    Access access(JdbcClient db) {
        return new JdbcAccess(db);
    }

    @Bean
    PlayerAccounts playerAccounts(
            @Value("${ebenyra.identity.player-account-url:}") String url,
            @Value("${ebenyra.identity.player-account-token:}") String token,
            TransportProperties transport) {
        requireTransport(url, transport);
        return new HttpPlayerAccounts(url, token);
    }

    @Bean
    ContextSigner contextSigner(IdentityProperties properties) {
        return new Es256ContextSigner(
                properties.signing().keysFile(), properties.signing().activeKey());
    }

    @Bean
    Authorization authorization(Directory directory, Access access, Factors factors, PasskeyStore passkeys) {
        return new Authorization(directory, access, factors, passkeys);
    }

    @Bean
    Evaluations evaluations(
            UnitOfWork transaction,
            EpochGate epochs,
            Authorization authorization,
            Access access,
            Subjects subjects,
            Sessions sessions,
            Journal journal,
            Attempts attempts,
            PlayerAccounts accounts,
            ContextSigner signer,
            Clock clock,
            IdentityProperties properties,
            DecisionSeal seal) {
        Map<String, Map<String, Set<String>>> presenters = properties.presenters().entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> entry.getValue().targets().entrySet().stream()
                                .collect(
                                        Collectors.toMap(Map.Entry::getKey, target -> Set.copyOf(target.getValue())))));
        return new Evaluations(
                transaction,
                epochs,
                authorization,
                access,
                subjects,
                sessions,
                journal,
                attempts,
                accounts,
                signer,
                clock,
                presenters,
                properties.signing().readSample(),
                seal);
    }

    @Bean
    DecisionSeal decisionSeal(IdentityProperties properties) {
        return new HmacDecisionSeal(properties.decisionKeys(), properties.decisionKeyVersion());
    }

    @Bean
    EdgeViews edgeViews(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Authorization authorization,
            SessionService sessions,
            Access access,
            Journal journal,
            Clock clock) {
        return new EdgeViews(transaction, epochs, directory, authorization, sessions, access, journal, clock);
    }

    @Bean
    StandingAuthority standingAuthority(
            UnitOfWork transaction,
            EpochGate epochs,
            Authorization authorization,
            Access access,
            Subjects subjects,
            Sessions sessions,
            Journal journal,
            Clock clock,
            IdentityProperties properties,
            Staffing staffing) {
        Map<String, Set<String>> askers = properties.askers().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> Set.copyOf(entry.getValue())));
        return new StandingAuthority(
                transaction, epochs, authorization, access, subjects, sessions, journal, clock, askers, staffing);
    }

    @Bean
    KeyPublication keyPublication(
            UnitOfWork transaction, EpochGate epochs, Journal journal, ContextSigner signer, Clock clock) {
        return new KeyPublication(transaction, epochs, journal, signer, clock);
    }

    @Bean
    Governance governance(JdbcClient db, JsonMapper json) {
        return new JdbcGovernance(db, json);
    }

    @Bean
    Signatures signatures() {
        return new Ed25519Signatures();
    }

    @Bean
    Staffing staffing(
            Access access,
            Governance governance,
            Subjects subjects,
            Authorization authorization,
            Directory directory,
            Journal journal,
            Clock clock) {
        return new Staffing(access, governance, subjects, authorization, directory, journal, clock);
    }

    @Bean
    Actors actors(
            UnitOfWork transaction,
            EpochGate epochs,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Authorization authorization,
            Records records,
            Clock clock) {
        return new Actors(transaction, epochs, governance, subjects, sessions, authorization, records, clock);
    }

    @Bean
    Administration administration(
            Actors actors,
            Staffing staffing,
            Records records,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            Invitations invitations,
            Secrets secrets,
            Notices notices,
            Signatures signatures,
            Mailer mailer,
            Clock clock,
            IdentityProperties properties,
            Access access) {
        return new Administration(
                actors,
                staffing,
                records,
                new Administration.Ports(
                        governance,
                        subjects,
                        sessions,
                        factors,
                        passkeys,
                        federation,
                        invitations,
                        secrets,
                        notices,
                        signatures,
                        mailer,
                        access),
                new Bootstrap.Settings(properties.environment(), properties.deployment()),
                clock);
    }

    @Bean
    Commanding commanding(
            Actors actors,
            Staffing staffing,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Records records,
            Clock clock,
            Access access) {
        return new Commanding(actors, staffing, governance, subjects, sessions, records, clock, access);
    }

    @Bean
    SecurityFeeds securityFeeds(UnitOfWork transaction, EpochGate epochs, Journal journal, Governance governance) {
        return new SecurityFeeds(transaction, epochs, journal, governance);
    }
}
