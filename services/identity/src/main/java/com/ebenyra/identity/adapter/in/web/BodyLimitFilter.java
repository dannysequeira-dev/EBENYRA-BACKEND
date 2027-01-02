package com.ebenyra.identity.adapter.in.web;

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
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses a request body above 16 KiB, or 64 KiB for the batch of session checks, whether or not it states its length.
 * Runs after authentication.
 */
@Component
public class BodyLimitFilter extends OncePerRequestFilter {

    static final int LIMIT = 16 * 1024;

    /** 200 sessions with their scopes and permissions. */
    static final int BATCH_LIMIT = 64 * 1024;

    private static final String BATCH = "/internal/v1/identity/session-checks";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        int limit = BATCH.equals(request.getRequestURI()) ? BATCH_LIMIT : LIMIT;
        if (request.getContentLengthLong() > limit) {
            refuse(response);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(limit + 1);
        if (body.length > limit) {
            refuse(response);
            return;
        }
        chain.doFilter(new Buffered(request, body), response);
    }

    private static void refuse(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setContentType("application/json");
        // The correlation id is restricted to a safe alphabet by CorrelationFilter.
        response.getWriter()
                .write("{\"code\":\"REQUEST_TOO_LARGE\",\"message\":\"The request body is too large\","
                        + "\"correlationId\":\"" + MDC.get(CorrelationFilter.MDC_KEY) + "\",\"retryable\":false}");
    }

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
