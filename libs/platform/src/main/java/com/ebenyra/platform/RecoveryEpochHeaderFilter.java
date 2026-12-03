package com.ebenyra.platform;

import com.ebenyra.platform.core.FenceLease;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * An owner effect command carries the recovery epoch that its sender holds. A command without it is
 * refused, and so is one with another epoch than this service holds, before any use case runs. It
 * adds nothing to the guarantee of admission: it stops a sender that is in another epoch from
 * getting as far as a write.
 */
public final class RecoveryEpochHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "Ebenyra-Recovery-Epoch";

    private static final Pattern EPOCH = Pattern.compile("0|[1-9][0-9]{0,17}");

    private final FenceMonitor monitor;
    private final List<String> patterns;
    private final AntPathMatcher matcher = new AntPathMatcher();

    /**
     * @param patterns Ant patterns of the paths whose POST requests are effect commands
     */
    public RecoveryEpochHeaderFilter(FenceMonitor monitor, List<String> patterns) {
        this.monitor = monitor;
        this.patterns = List.copyOf(patterns);
    }

    private boolean isEffect(HttpServletRequest request) {
        return HttpMethod.POST.matches(request.getMethod())
                && patterns.stream().anyMatch(pattern -> matcher.match(pattern, request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!isEffect(request)) {
            chain.doFilter(request, response);
            return;
        }
        Optional<FenceLease> lease = monitor.lease();
        if (lease.isEmpty()) {
            refuse(response, 503, "RECOVERY_FENCE_UNAVAILABLE", "No valid recovery lease is held");
            return;
        }
        String header = request.getHeader(HEADER);
        if (header == null || !EPOCH.matcher(header).matches()) {
            refuse(response, 400, "RECOVERY_EPOCH_REQUIRED", "The recovery epoch of the sender is required");
        } else if (Long.parseLong(header) != lease.get().epoch()) {
            refuse(response, 503, "RECOVERY_EPOCH_MISMATCH", "The sender is in another recovery epoch");
        } else {
            chain.doFilter(request, response);
        }
    }

    private void refuse(HttpServletResponse response, int status, String code, String message) throws IOException {
        monitor.recordRefusal(code);
        response.setStatus(status);
        response.setContentType("application/json");
        // The correlation id is restricted to a safe alphabet by CorrelationFilter.
        response.getWriter()
                .write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"correlationId\":\""
                        + MDC.get(CorrelationFilter.MDC_KEY) + "\",\"retryable\":" + (status == 503) + "}");
    }
}
