package dev.resilience4cata.nativeimage.spring.feign;

import feign.RequestInterceptor;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Registers {@link FeignPrices} (component scanning finds this test configuration in every test context), and points
 * it at this application's own server. Its port is known only once the server runs, but in an AOT-processed
 * application (a native image) Spring Cloud OpenFeign resolves a client's url at build time, and its
 * lazy-attributes-resolution, which would read it later, is not supported by its AOT processing. So the url names only
 * the host, and this interceptor sets the target of each request.
 */
@Configuration(proxyBeanMethods = false)
@EnableFeignClients(clients = FeignPrices.class)
public class SelfTarget {

    @Bean
    RequestInterceptor feignPricesTarget(Environment environment) {
        return template -> template.target("http://localhost:" + environment.getRequiredProperty("local.server.port"));
    }
}
