package com.ebenyra.identitye2e;

import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.HostProof;
import com.ebenyra.tenancypolicy.application.port.OperatorChangeEffects;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import com.ebenyra.tenancypolicy.domain.DomainProof;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Test sources only: what S02 and a resolver will answer. A deployment has no such bean, and its adapters confirm
 * nothing.
 */
@TestConfiguration(proxyBeanMethods = false)
public class Stubs {

    static volatile RequesterAuthority.Decision decision = RequesterAuthority.Decision.AUTHORIZED;
    static volatile long answerAgeSeconds;
    static volatile OptionalInt administrators = OptionalInt.of(2);
    static volatile OperatorChangeEffects.Effect effect = OperatorChangeEffects.Effect.PERMITTED;
    static final Map<String, DomainProof.Lookup> LOOKUPS = new ConcurrentHashMap<>();

    /** Hosts whose lookup fails with an exception. */
    static final Set<String> BROKEN = ConcurrentHashMap.newKeySet();

    static void reset() {
        decision = RequesterAuthority.Decision.AUTHORIZED;
        answerAgeSeconds = 0;
        administrators = OptionalInt.of(2);
        effect = OperatorChangeEffects.Effect.PERMITTED;
    }

    /** Every SQL statement that the service prepares, while a test records. */
    static final List<String> SQL = new CopyOnWriteArrayList<>();

    static volatile boolean recording;

    @Bean
    static BeanPostProcessor statementRecorder() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof DataSource source && "dataSource".equals(name) ? recorded(source) : bean;
            }
        };
    }

    private static DataSource recorded(DataSource source) {
        return new DelegatingDataSource(source) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection target = super.getConnection();
                return (Connection) Proxy.newProxyInstance(
                        Stubs.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                            // Only the statements of requests: the monitor reads on its own thread.
                            if (recording
                                    && method.getName().startsWith("prepare")
                                    && Thread.currentThread().getName().startsWith("tomcat")) {
                                SQL.add((String) args[0]);
                            }
                            try {
                                return method.invoke(target, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
        };
    }

    @Bean
    @Primary
    RequesterAuthority stubAuthority() {
        return (String requester, String permission, String scopeKind, UUID tenantId, UUID bookId) ->
                new RequesterAuthority.Answer(
                        decision, System.nanoTime() - TimeUnit.SECONDS.toNanos(answerAgeSeconds), UUID.randomUUID());
    }

    @Bean
    @Primary
    AdministratorDirectory stubAdministrators() {
        return (tenantId, requester) -> new AdministratorDirectory.Count(administrators, System.nanoTime());
    }

    @Bean
    @Primary
    OperatorChangeEffects stubEffects() {
        return (tenantId, bookId, operatorId) -> new OperatorChangeEffects.Answer(effect, System.nanoTime());
    }

    @Bean
    @Primary
    HostProof stubProof() {
        return (host, challenge) -> {
            if (BROKEN.contains(host)) {
                throw new IllegalStateException("synthetic resolver failure");
            }
            return LOOKUPS.getOrDefault(host, DomainProof.Lookup.MATCH);
        };
    }
}
