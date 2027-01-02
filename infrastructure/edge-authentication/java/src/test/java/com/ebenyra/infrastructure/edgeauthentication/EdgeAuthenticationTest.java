package com.ebenyra.infrastructure.edgeauthentication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.platform.PlatformAutoConfiguration;
import com.ebenyra.infrastructure.platform.ServiceAuthFilter;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

/** The replacement of the workload filter, shown by starting a context with the unchanged platform (T501). */
class EdgeAuthenticationTest {

    private static final String DIGEST = "1".repeat(64);

    private static EdgeRoutes routes(boolean legacyAllowed, EdgeAuthentication... classes) {
        List<EdgeRoute> routes = java.util.Arrays.stream(classes)
                .map(value -> new EdgeRoute("GET", Pattern.compile("/a"), EdgeAudience.STAFF, value))
                .toList();
        return new EdgeRoutes(routes, "staff.invalid", "", legacyAllowed);
    }

    private static ServiceAuthProperties callers() {
        return new ServiceAuthProperties(
                Map.of("a", new ServiceAuthProperties.Client(DIGEST, null, List.of(), List.of(), false, null)));
    }

    @Configuration(proxyBeanMethods = false)
    @Import(EdgeAuthenticationConfiguration.class)
    static class Gateway {
        @Bean
        EdgeRouteSource edgeRoutes() {
            return () -> routes(false, EdgeAuthentication.SESSION);
        }
    }

    private static WebApplicationContextRunner runner() {
        return new WebApplicationContextRunner()
                .withPropertyValues("ebenyra.transport.insecure-allowed=true")
                .withConfiguration(AutoConfigurations.of(PlatformAutoConfiguration.class));
    }

    @Test
    void theEdgeFilterTakesThePlaceAndTheOrderOfTheWorkloadFilterWithoutAChangeOfThePlatform() {
        runner().withUserConfiguration(Gateway.class).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean("serviceAuthFilter");
            var registration = (FilterRegistrationBean<?>) context.getBean("edgeAuthenticationFilter");
            assertThat(registration.getFilter()).isInstanceOf(EdgeAuthenticationFilter.class);
            assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 10);
            assertThat(context.getBeansOfType(FilterRegistrationBean.class).values())
                    .noneMatch(bean -> bean.getFilter() instanceof ServiceAuthFilter);
        });
    }

    @Test
    void withoutTheImportThePlatformFilterStays() {
        runner().withPropertyValues("ebenyra.auth.callers.a.token-sha256=" + DIGEST)
                .run(context -> assertThat(context).hasBean("serviceAuthFilter"));
    }

    @Test
    void startupFailsWithoutARouteTable() {
        runner().withUserConfiguration(EdgeAuthenticationConfiguration.class)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void startupFailsWhenTheReplacedFilterIsMissingOrIsAnotherOne() {
        var replacement = EdgeAuthenticationConfiguration.edgeAuthenticationReplacement();
        var empty = new DefaultListableBeanFactory();
        assertThatThrownBy(() -> replacement.postProcessBeanDefinitionRegistry(empty))
                .hasMessageContaining("no serviceAuthFilter");
        var renamed = new DefaultListableBeanFactory();
        renamed.registerBeanDefinition("serviceAuthFilter", new RootBeanDefinition(Object.class));
        assertThatThrownBy(() -> replacement.postProcessBeanDefinitionRegistry(renamed))
                .hasMessageContaining("not the filter of the platform");
    }

    @Test
    void aRouteWithoutAClassAndALegacyRouteOutsideASandboxStopTheStart() {
        assertThatThrownBy(() -> new EdgeAuthenticationFilter(routes(true, (EdgeAuthentication) null), callers()))
                .hasMessageContaining("no authentication class");
        assertThatThrownBy(() -> new EdgeAuthenticationFilter(routes(false, EdgeAuthentication.WORKLOAD), callers()))
                .hasMessageContaining("sandboxes only");
    }
}
