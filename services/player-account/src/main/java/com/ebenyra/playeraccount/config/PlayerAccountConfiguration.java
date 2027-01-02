package com.ebenyra.playeraccount.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.playeraccount.adapter.in.scheduling.IdentityWitnessJob;
import com.ebenyra.playeraccount.adapter.out.crypto.AesSealer;
import com.ebenyra.playeraccount.adapter.out.crypto.Ed25519AuthorityKeys;
import com.ebenyra.playeraccount.adapter.out.eligibility.HttpEligibilityAuthorities;
import com.ebenyra.playeraccount.adapter.out.identity.HttpIdentityAuthority;
import com.ebenyra.playeraccount.adapter.out.identity.HttpIdentitySource;
import com.ebenyra.playeraccount.adapter.out.persistence.JdbcIdentityWitness;
import com.ebenyra.playeraccount.adapter.out.tenancy.HttpBookDirectory;
import com.ebenyra.playeraccount.application.AccountChanges;
import com.ebenyra.playeraccount.application.ChangeService;
import com.ebenyra.playeraccount.application.Commands;
import com.ebenyra.playeraccount.application.EpochService;
import com.ebenyra.playeraccount.application.SelfService;
import com.ebenyra.playeraccount.application.StaffService;
import com.ebenyra.playeraccount.application.WitnessService;
import com.ebenyra.playeraccount.application.WorkloadService;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.AuthorityKeys;
import com.ebenyra.playeraccount.application.port.BookDirectory;
import com.ebenyra.playeraccount.application.port.EligibilityAuthorities;
import com.ebenyra.playeraccount.application.port.IdentityWitness;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.RequesterAuthority;
import com.ebenyra.playeraccount.application.port.Sealer;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import java.time.Clock;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The composition root of S03. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(PlayerAccountProperties.class)
public class PlayerAccountConfiguration {

    /** Every route of a person, for the filter of the delegated context. */
    @Bean
    static BeanFactoryPostProcessor humanRoutes() {
        return factory -> {
            int number = 0;
            for (DelegatedRoute route : HumanRoutes.all()) {
                factory.registerSingleton("humanRoute" + number++, route);
            }
        };
    }

    @Bean
    EpochService epochService(UnitOfWork transaction, TransactionContext context, PlayerAccountProperties properties) {
        return new EpochService(transaction, context, properties.securityEpochFloor());
    }

    @Bean
    IdentityWitness identityWitness(JdbcClient db) {
        return new JdbcIdentityWitness(db);
    }

    @Bean
    Commands commands(
            UnitOfWork transaction,
            TransactionContext context,
            Journal journal,
            EpochService epochs,
            IdentityWitness witness,
            ServiceAuthProperties callers) {
        CallerRules.require(callers);
        return new Commands(transaction, context, journal, epochs, witness);
    }

    @Bean
    AccountChanges accountChanges(AccountStore accounts, Records records, Journal journal, TransactionContext context) {
        return new AccountChanges(accounts, records, journal, context);
    }

    @Bean
    BookDirectory bookDirectory(
            @Value("${ebenyra.players.tenancy-url:}") String url,
            @Value("${ebenyra.players.tenancy-token:}") String token,
            @Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        secure(url, insecureAllowed);
        return new HttpBookDirectory(url, token, Clock.systemUTC());
    }

    @Bean
    RequesterAuthority requesterAuthority(
            @Value("${ebenyra.players.identity-url:}") String url,
            @Value("${ebenyra.players.identity-token:}") String token,
            @Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        secure(url, insecureAllowed);
        return new HttpIdentityAuthority(url, token);
    }

    @Bean
    EligibilityAuthorities eligibilityAuthorities(
            @Value("${ebenyra.players.eligibility.s04-url:}") String s04,
            @Value("${ebenyra.players.eligibility.s05-url:}") String s05,
            @Value("${ebenyra.players.eligibility.s18-url:}") String s18,
            @Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        secure(s04, insecureAllowed);
        secure(s05, insecureAllowed);
        secure(s18, insecureAllowed);
        return new HttpEligibilityAuthorities(Map.of("S04", s04, "S05", s05, "S18", s18));
    }

    @Bean
    Sealer sealer(PlayerAccountProperties properties) {
        return new AesSealer(properties.profileKeys(), properties.profileKeyVersion());
    }

    @Bean
    SelfService selfService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            BookDirectory directory,
            PlayerAccountProperties properties) {
        return new SelfService(
                commands,
                changes,
                accounts,
                records,
                context,
                directory,
                new SelfService.Settings(
                        properties.termsVersion(), properties.numberStart(), properties.numberBlock()));
    }

    @Bean
    StaffService staffService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            Journal journal,
            Sealer sealer,
            PlayerAccountProperties properties) {
        return new StaffService(
                commands, changes, accounts, records, context, journal, sealer, properties.revealsPerHour());
    }

    @Bean
    ChangeService changeService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            RequesterAuthority authority) {
        return new ChangeService(commands, changes, accounts, records, context, authority);
    }

    @Bean
    WorkloadService workloadService(
            Commands commands,
            UnitOfWork transaction,
            TransactionContext context,
            EpochService epochs,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            Journal journal,
            EligibilityAuthorities authorities) {
        return new WorkloadService(
                commands, transaction, context, epochs, changes, accounts, records, journal, authorities);
    }

    @Bean
    AuthorityKeys authorityKeys(@Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        return new Ed25519AuthorityKeys(insecureAllowed);
    }

    @Bean
    WitnessService witnessService(
            UnitOfWork transaction,
            IdentityWitness witness,
            AuthorityKeys keys,
            @Value("${ebenyra.players.identity-url:}") String url,
            @Value("${ebenyra.players.identity-token:}") String token,
            @Value("${ebenyra.players.environment:}") String environment,
            @Value("${ebenyra.players.deployment:}") String deployment,
            @Value("${ebenyra.delegated-context.epoch-floor:1}") long identityEpochFloor) {
        return new WitnessService(
                transaction,
                new HttpIdentitySource(url, token),
                witness,
                new WitnessService.Declaration(identityEpochFloor, environment, deployment),
                keys,
                Clock.systemUTC());
    }

    /** Without the address of S02 nothing is polled, and nothing is witnessed. */
    @Bean
    @ConditionalOnExpression("!'${ebenyra.players.identity-url:}'.isBlank()")
    IdentityWitnessJob identityWitnessJob(WitnessService witness) {
        return new IdentityWitnessJob(witness);
    }

    private static void secure(String url, boolean insecureAllowed) {
        if (url.startsWith("http://") && !insecureAllowed) {
            throw new IllegalStateException("Plain HTTP to another service is for isolated sandboxes only");
        }
    }
}
