package com.ebenyra.sportsfeedadapter.adapter.in.web;

import com.ebenyra.infrastructure.platform.Caller;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * A provider's requests are counted per minute, the refused ones too. The count is of this process: it bounds the
 * work of one instance, and the quota of accepted messages stays with the store.
 */
@Component
public final class PartnerRateLimit implements HandlerInterceptor, WebMvcConfigurer {

    private final int perMinute;
    private final Clock clock;
    // Only authenticated callers are counted, so there are as many entries as configured providers.
    private final Map<String, Integer> counts = new HashMap<>();
    private long minute;

    @Autowired
    public PartnerRateLimit(@Value("${ebenyra.feed.requests-per-minute:1200}") int perMinute) {
        this(perMinute, Clock.systemUTC());
    }

    PartnerRateLimit(int perMinute, Clock clock) {
        if (perMinute < 1) {
            throw new IllegalStateException("The request limit must be positive");
        }
        this.perMinute = perMinute;
        this.clock = clock;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method
                && method.getBeanType() == PartnerFeedController.class
                && request.getAttribute(Caller.ATTRIBUTE) instanceof Caller caller
                && !admit(caller.name())) {
            response.setStatus(429);
            response.setHeader("Retry-After", "60");
            return false;
        }
        return true;
    }

    synchronized boolean admit(String provider) {
        long now = clock.millis() / 60_000;
        if (now != minute) {
            minute = now;
            counts.clear();
        }
        return counts.merge(provider, 1, Integer::sum) <= perMinute;
    }
}
