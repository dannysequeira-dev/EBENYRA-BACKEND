package com.ebenyra.infrastructure.delegatedcontext;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs after ServiceAuthFilter, which has authenticated the workload. A delegating caller needs exactly one context on
 * a declared route; another caller may not send one. The handler then sees the workload with the permissions of the
 * context cut to the ceiling of that workload, and with the scope of the context only.
 */
public final class DelegatedContextFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(DelegatedContextFilter.class);
    private static final int MAX_BODY = 64 * 1024;

    private final ContextVerifier verifier;
    private final Map<String, DelegatedContextProperties.Presenter> presenters;
    private final List<DelegatedRoute> routes;

    public DelegatedContextFilter(
            ContextVerifier verifier,
            Map<String, DelegatedContextProperties.Presenter> presenters,
            List<DelegatedRoute> routes) {
        this.verifier = verifier;
        this.presenters = Map.copyOf(presenters);
        this.routes = List.copyOf(routes);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Caller caller = (Caller) request.getAttribute(Caller.ATTRIBUTE);
        List<String> sent = Collections.list(request.getHeaders(DelegatedContext.HEADER));
        DelegatedContextProperties.Presenter presenter = caller == null ? null : presenters.get(caller.name());
        if (presenter == null) {
            if (sent.isEmpty()) {
                chain.doFilter(request, response);
            } else {
                refuse(response, "NOT_DELEGATING");
            }
            return;
        }
        if (sent.size() != 1) {
            refuse(response, "CONTEXT_COUNT");
            return;
        }
        DelegatedRoute route = routes.stream()
                .filter(candidate -> candidate.matches(request.getMethod(), request.getRequestURI()))
                .findFirst()
                .orElse(null);
        if (route == null) {
            refuse(response, "ROUTE");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            refuse(response, "BODY_SIZE");
            return;
        }
        DelegatedContext context;
        try {
            context = verifier.verify(sent.getFirst(), caller.name(), binding(route, request, body));
        } catch (ContextRefused refused) {
            refuse(response, refused.getMessage());
            return;
        }
        Set<String> effective = context.permissions().stream()
                .filter(presenter.permissions()::contains)
                .collect(Collectors.toUnmodifiableSet());
        Set<Scope> scopes = context.scope() instanceof ContextScope.Book book
                ? Set.of(new Scope(book.tenantId(), book.bookId()))
                : Set.of();
        request.setAttribute(Caller.ATTRIBUTE, new Caller(caller.name(), effective, scopes, false));
        request.setAttribute(DelegatedContext.ATTRIBUTE, context);
        request.setAttribute(
                Originator.ATTRIBUTE,
                new Originator(
                        context.principalKind().name(),
                        context.subject(),
                        context.decisionId(),
                        context.grantVersion()));
        chain.doFilter(new Buffered(request, body), response);
    }

    private static RequestBinding binding(DelegatedRoute route, HttpServletRequest request, byte[] body) {
        if (route.operation() == null) {
            return null;
        }
        String key;
        try {
            key = route.operationKey().apply(body, request.getQueryString());
        } catch (RuntimeException unreadable) {
            throw new ContextRefused("OPERATION_KEY");
        }
        return RequestBinding.of(
                route.operation(), key, request.getMethod(), request.getRequestURI(), request.getQueryString(), body);
    }

    private static void refuse(HttpServletResponse response, String reason) throws IOException {
        // The reason is one of the own codes; nothing of the context is logged.
        LOG.info("A delegated call was refused: {}", reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType("application/json");
        // The correlation id is restricted to a safe alphabet by CorrelationFilter.
        response.getWriter()
                .write("{\"code\":\"UNAUTHENTICATED\",\"message\":\"Authentication is required\","
                        + "\"correlationId\":\"" + MDC.get(CorrelationFilter.MDC_KEY) + "\",\"retryable\":false}");
    }

    /** The bytes that were hashed are the bytes that the handler reads. */
    private static final class Buffered extends HttpServletRequestWrapper {

        private final byte[] body;

        Buffered(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bytes = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return bytes.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return bytes.read(target, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return bytes.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("The body is read at once");
                }
            };
        }
    }
}
