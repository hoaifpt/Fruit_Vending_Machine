package com.fruitmachine.backend.machine.kiosk.config;

import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.machine.kiosk.ratelimit.KioskPairingRateLimitInterceptor;
import com.fruitmachine.backend.machine.kiosk.ratelimit.KioskRateLimitInterceptor;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Issue #78: kiosk pairing and per-credential rate limits; collaborators looked up lazily so MVC test slices still start. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KioskProperties.class)
@RequiredArgsConstructor
public class KioskWebConfig implements WebMvcConfigurer {
    private final ObjectProvider<SlidingWindowRateLimiter> limiter;
    private final ObjectProvider<ClientIpResolver> clients;
    private final ObjectProvider<Clock> clock;
    private final KioskProperties properties;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        SlidingWindowRateLimiter rateLimiter = limiter.getIfAvailable();
        ClientIpResolver resolver = clients.getIfAvailable();
        Clock time = clock.getIfAvailable();
        if (rateLimiter == null || resolver == null || time == null) return;
        registry.addInterceptor(new KioskPairingRateLimitInterceptor(rateLimiter, resolver, properties)).addPathPatterns("/api/v1/public/kiosk-pairings");
        registry.addInterceptor(new KioskRateLimitInterceptor(rateLimiter, properties, time)).addPathPatterns("/api/v1/kiosk", "/api/v1/kiosk/**");
    }
}
