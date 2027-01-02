package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.infrastructure.platform.Caller;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Every use of a takedown credential is counted and logged, reading included (D012-22). */
@Component
public class TakedownAlarm implements WebMvcConfigurer, HandlerInterceptor {

    /** The name of a caller entry that is a takedown credential begins with this. */
    public static final String PREFIX = "takedown";

    private static final Logger LOG = LoggerFactory.getLogger(TakedownAlarm.class);

    private final Counter uses;

    public TakedownAlarm(MeterRegistry meters) {
        this.uses = meters.counter("ebenyra.publication.takedown.uses");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getAttribute(Caller.ATTRIBUTE) instanceof Caller caller
                && caller.name().startsWith(PREFIX)) {
            uses.increment();
            LOG.warn("Takedown credential {} used: {} {}", caller.name(), request.getMethod(), request.getRequestURI());
        }
        return true;
    }
}
