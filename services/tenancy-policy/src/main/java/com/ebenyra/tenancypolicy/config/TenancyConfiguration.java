package com.ebenyra.tenancypolicy.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportProperties;
import com.ebenyra.tenancypolicy.adapter.in.scheduling.IdentityWitnessJob;
import com.ebenyra.tenancypolicy.adapter.out.crypto.Ed25519AuthorityKeys;
import com.ebenyra.tenancypolicy.adapter.out.hostproof.SandboxHostProof;
import com.ebenyra.tenancypolicy.adapter.out.identity.HttpIdentityAuthority;
import com.ebenyra.tenancypolicy.adapter.out.identity.HttpIdentitySource;
import com.ebenyra.tenancypolicy.adapter.out.persistence.JdbcIdentityWitness;
import com.ebenyra.tenancypolicy.application.BookService;
import com.ebenyra.tenancypolicy.application.ChangeLedger;
import com.ebenyra.tenancypolicy.application.ChangeService;
import com.ebenyra.tenancypolicy.application.Commands;
import com.ebenyra.tenancypolicy.application.DirectoryService;
import com.ebenyra.tenancypolicy.application.DirectoryWriter;
import com.ebenyra.tenancypolicy.application.DomainService;
import com.ebenyra.tenancypolicy.application.EpochService;
import com.ebenyra.tenancypolicy.application.Facts;
import com.ebenyra.tenancypolicy.application.IdentityWitnessService;
import com.ebenyra.tenancypolicy.application.OrganizationService;
import com.ebenyra.tenancypolicy.application.PolicyReader;
import com.ebenyra.tenancypolicy.application.PolicyService;
import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.AuthorityKeys;
import com.ebenyra.tenancypolicy.application.port.HostProof;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.OperatorChangeEffects;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Policies;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The composition root of S01. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(TenancyProperties.class)
public class TenancyConfiguration {

    @Bean
    HostProof hostProof(TenancyProperties properties, TransportProperties transport) {
        String suffix = properties.syntheticProofSuffix();
        if (suffix != null && !suffix.isBlank() && !transport.insecureAllowed()) {
            throw new IllegalStateException("The synthetic host proof is for isolated sandboxes only");
        }
        return new SandboxHostProof(suffix);
    }

    @Bean
    PolicyReader policyReader(Policies policies, Records records) {
        return new PolicyReader(policies, records);
    }

    @Bean
    DirectoryWriter directoryWriter(
            Organization organization,
            Records records,
            Journal journal,
            TransactionContext context,
            PolicyReader reader) {
        return new DirectoryWriter(organization, records, journal, context, reader);
    }

    @Bean
    EpochService epochService(
            UnitOfWork transaction,
            TransactionContext context,
            Journal journal,
            Organization organization,
            Records records,
            DirectoryWriter directory,
            TenancyProperties properties) {
        return new EpochService(
                transaction, context, journal, organization, records, directory, properties.securityEpochFloor());
    }

    @Bean
    Commands commands(
            UnitOfWork transaction,
            TransactionContext context,
            Journal journal,
            EpochService epochs,
            ServiceAuthProperties callers) {
        CallerRules.require(callers);
        return new Commands(transaction, context, journal, epochs);
    }

    @Bean
    ChangeLedger changeLedger(Records records, TransactionContext context) {
        return new ChangeLedger(records, context);
    }

    @Bean
    Facts facts(Journal journal) {
        return new Facts(journal);
    }

    @Bean
    OrganizationService organizationService(
            Commands commands,
            Organization organization,
            Records records,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            TenancyProperties properties) {
        return new OrganizationService(
                commands,
                organization,
                records,
                context,
                directory,
                changes,
                facts,
                Set.copyOf(properties.rolloutWorkloads()),
                new OrganizationService.BookLimits(properties.maxBooksPerTenant(), properties.maxBooks()));
    }

    @Bean
    BookService bookService(
            Commands commands,
            Organization organization,
            Records records,
            Policies policies,
            PolicyReader reader,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            AdministratorDirectory administrators,
            TenancyProperties properties) {
        return new BookService(
                commands,
                organization,
                records,
                policies,
                reader,
                context,
                directory,
                changes,
                facts,
                administrators,
                Set.copyOf(properties.rolloutWorkloads()));
    }

    @Bean
    PolicyService policyService(
            Commands commands,
            Organization organization,
            Records records,
            Policies policies,
            PolicyReader reader,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts) {
        return new PolicyService(commands, organization, records, policies, reader, context, directory, changes, facts);
    }

    @Bean
    DomainService domainService(
            Commands commands,
            UnitOfWork transaction,
            EpochService epochs,
            Organization organization,
            Records records,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            Journal journal,
            HostProof proof,
            TenancyProperties properties) {
        return new DomainService(
                commands,
                transaction,
                epochs,
                organization,
                records,
                context,
                directory,
                changes,
                facts,
                journal,
                proof,
                properties.reservedHostSuffixes());
    }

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
    HttpIdentityAuthority identityAuthority(
            @Value("${ebenyra.tenancy.identity-url:}") String url,
            @Value("${ebenyra.tenancy.identity-token:}") String token,
            @Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        if (url.startsWith("http://") && !insecureAllowed) {
            throw new IllegalStateException("Plain HTTP to another service is for isolated sandboxes only");
        }
        return new HttpIdentityAuthority(url, token);
    }

    @Bean
    ChangeService changeService(
            Commands commands,
            Records records,
            TransactionContext context,
            RequesterAuthority authority,
            AdministratorDirectory administrators,
            OperatorChangeEffects effects,
            OrganizationService organization,
            BookService books,
            PolicyService policies,
            DomainService domains) {
        return new ChangeService(
                commands, records, context, authority, administrators, effects, organization, books, policies, domains);
    }

    @Bean
    DirectoryService directoryService(
            Commands commands, Journal journal, Records records, TransactionContext context, IdentityWitness witness) {
        return new DirectoryService(commands, journal, records, context, witness);
    }

    @Bean
    IdentityWitness identityWitness(JdbcClient db) {
        return new JdbcIdentityWitness(db);
    }

    @Bean
    AuthorityKeys authorityKeys(@Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        return new Ed25519AuthorityKeys(insecureAllowed);
    }

    @Bean
    IdentityWitnessService identityWitnessService(
            UnitOfWork transaction,
            IdentityWitness witness,
            TransactionContext context,
            AuthorityKeys keys,
            TenancyProperties properties,
            @Value("${ebenyra.tenancy.identity-url:}") String url,
            @Value("${ebenyra.tenancy.identity-token:}") String token,
            @Value("${ebenyra.tenancy.environment:}") String environment,
            @Value("${ebenyra.tenancy.deployment:}") String deployment,
            @Value("${ebenyra.delegated-context.epoch-floor:1}") long identityEpochFloor) {
        return new IdentityWitnessService(
                transaction,
                new HttpIdentitySource(url, token),
                witness,
                context,
                new IdentityWitnessService.Declaration(identityEpochFloor, environment, deployment),
                keys,
                Clock.systemUTC());
    }

    /** Without the address of S02 nothing is polled, and nothing is witnessed. */
    @Bean
    @ConditionalOnExpression("!'${ebenyra.tenancy.identity-url:}'.isBlank()")
    IdentityWitnessJob identityWitnessJob(IdentityWitnessService witness) {
        return new IdentityWitnessJob(witness);
    }
}
