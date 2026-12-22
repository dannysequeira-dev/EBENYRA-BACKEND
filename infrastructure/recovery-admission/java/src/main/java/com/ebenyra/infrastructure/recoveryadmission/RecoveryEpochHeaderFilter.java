package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.infrastructure.platform.CorrelationFilter;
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
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * An owner effect command carries the recovery epoch that its sender holds. A command without it is
 * refused, and so is one with another epoch than this service holds, before any use case runs.
 * The validated sender epoch remains bound while the synchronous handler runs: admission compares
 * it again with the lease selected inside the writing transaction.
 *
 * <p>The path is matched the way Spring routes it: parsed as a request path, with each segment decoded
 * and its path parameters ({@code ;x=1}) dropped. A matching on the raw URI would let a variant that
 * still reaches the handler skip this filter.
 */
public final class RecoveryEpochHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "Ebenyra-Recovery-Epoch";

    private static final Pattern EPOCH = Pattern.compile("0|[1-9][0-9]{0,17}");

    private final FenceMonitor monitor;
    private final List<PathPattern> patterns;

    /**
     * @param patterns patterns of the paths whose POST requests are effect commands, in the syntax
     *     that Spring MVC routes with
     */
    public RecoveryEpochHeaderFilter(FenceMonitor monitor, List<String> patterns) {
        this.monitor = monitor;
        PathPatternParser parser = new PathPatternParser();
        this.patterns = patterns.stream().map(parser::parse).toList();
    }

    private boolean isEffect(HttpServletRequest request) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return false;
        }
        RequestPath path = ServletRequestPathUtils.parse(request);
        return patterns.stream().anyMatch(pattern -> pattern.matches(path.pathWithinApplication()));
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
            return;
        }
        long senderEpoch = Long.parseLong(header);
        if (senderEpoch != lease.get().epoch()) {
            refuse(response, 503, "RECOVERY_EPOCH_MISMATCH", "The sender is in another recovery epoch");
            return;
        }
        try {
            SenderEpoch.bind(senderEpoch).call(() -> {
                chain.doFilter(request, response);
                return null;
            });
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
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
