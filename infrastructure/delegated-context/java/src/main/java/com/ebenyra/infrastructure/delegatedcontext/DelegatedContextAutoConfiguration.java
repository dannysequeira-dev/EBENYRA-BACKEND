package com.ebenyra.infrastructure.delegatedcontext;

import com.ebenyra.infrastructure.platform.PlatformAutoConfiguration;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/** Active only in a service that names itself as an audience. S02 signs and does not. */
@AutoConfiguration(after = PlatformAutoConfiguration.class)
@ConditionalOnProperty("ebenyra.delegated-context.audience")
@EnableConfigurationProperties(DelegatedContextProperties.class)
public class DelegatedContextAutoConfiguration {

    @Bean
    RemoteClock remoteClock() {
        return new RemoteClock(System::nanoTime);
    }

    @Bean
    KeySet delegatedContextKeys(
            DelegatedContextProperties properties, TransportProperties transport, RemoteClock clock) {
        if (!"https".equals(properties.jwksUrl().getScheme()) && !transport.insecureAllowed()) {
            throw new IllegalStateException("Plain HTTP to another service is for isolated sandboxes only");
        }
        return new KeySet(
                new HttpKeySource(properties.jwksUrl(), properties.jwksToken()),
                clock,
                System::nanoTime,
                properties.epochFloor());
    }

    @Bean(destroyMethod = "close")
    KeyRefresher keyRefresher(KeySet keys) {
        return new KeyRefresher(keys);
    }

    @Bean
    FilterRegistrationBean<DelegatedContextFilter> delegatedContextFilter(
            DelegatedContextProperties properties,
            ServiceAuthProperties callers,
            KeySet keys,
            ObjectProvider<DelegatedRoute> routes) {
        requireNoOwnAuthority(properties, callers);
        FilterRegistrationBean<DelegatedContextFilter> bean = new FilterRegistrationBean<>(new DelegatedContextFilter(
                new ContextVerifier(keys, properties.audience()),
                properties.presenters(),
                routes.orderedStream().toList()));
        // Directly after ServiceAuthFilter.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return bean;
    }

    /** A delegating caller holds no permission and no scope of its own. */
    static void requireNoOwnAuthority(DelegatedContextProperties properties, ServiceAuthProperties callers) {
        properties.presenters().keySet().forEach(name -> {
            ServiceAuthProperties.Client client = callers.callers().get(name);
            if (client == null
                    || !client.permissions().isEmpty()
                    || !client.scopes().isEmpty()
                    || client.allScopes()) {
                throw new IllegalStateException(
                        "Delegating caller " + name + " must be a caller without permissions and scopes of its own");
            }
        });
    }
}
