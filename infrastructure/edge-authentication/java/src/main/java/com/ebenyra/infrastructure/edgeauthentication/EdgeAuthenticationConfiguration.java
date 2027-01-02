package com.ebenyra.infrastructure.edgeauthentication;

import com.ebenyra.infrastructure.platform.ServiceAuthFilter;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Puts the edge filter where the platform puts ServiceAuthFilter, without a change of the platform. The gateway imports
 * this class; nothing activates it by being on the classpath. Startup fails if the platform no longer registers that
 * filter under the same name, or if no route table is given.
 */
@Configuration(proxyBeanMethods = false)
public class EdgeAuthenticationConfiguration {

    private static final String REPLACED = "serviceAuthFilter";

    @Bean
    static BeanDefinitionRegistryPostProcessor edgeAuthenticationReplacement() {
        return new BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                if (!registry.containsBeanDefinition(REPLACED)) {
                    throw new IllegalStateException("The platform registers no " + REPLACED + " to replace");
                }
                BeanDefinition definition = registry.getBeanDefinition(REPLACED);
                String factory = definition.getFactoryBeanName();
                if (!REPLACED.equals(definition.getFactoryMethodName())
                        || factory == null
                        || !factory.endsWith("PlatformAutoConfiguration")) {
                    throw new IllegalStateException(REPLACED + " is not the filter of the platform");
                }
                registry.removeBeanDefinition(REPLACED);
            }

            @Override
            public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
                // Everything is done on the definitions.
            }
        };
    }

    @Bean
    FilterRegistrationBean<EdgeAuthenticationFilter> edgeAuthenticationFilter(
            EdgeRouteSource routes, ServiceAuthProperties callers) {
        var bean = new FilterRegistrationBean<>(new EdgeAuthenticationFilter(routes.routes(), callers));
        // The place of the replaced filter: after correlation and observation, before any handler.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return bean;
    }

    /** No second way in: a workload filter registered under another name would judge the routes of people. */
    @Bean
    SmartInitializingSingleton noOtherWorkloadFilter(ConfigurableListableBeanFactory beans) {
        return () -> {
            boolean registered = beans.getBeansOfType(FilterRegistrationBean.class).values().stream()
                    .anyMatch(registration -> registration.getFilter() instanceof ServiceAuthFilter);
            if (registered || beans.getBeanNamesForType(ServiceAuthFilter.class).length > 0) {
                throw new IllegalStateException("A second workload filter is registered beside the edge filter");
            }
        };
    }
}
