package com.ebenyra.infrastructure.edgeauthentication;

import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.ServiceAuthFilter;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The door of the gateway, in the place of ServiceAuthFilter. A request for a route of people is checked for its host,
 * origin, header and cookie; a legacy route and a path without a route go to the workload filter while a legacy route
 * exists, and to 404 otherwise. A bearer token is never made up for a person.
 */
public final class EdgeAuthenticationFilter extends OncePerRequestFilter {

    private static final Pattern HOST = Pattern.compile("([a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(?::[0-9]{1,5})?");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.~-]{1,256}");

    private final EdgeRoutes table;
    private final ServiceAuthFilter legacy;

    public EdgeAuthenticationFilter(EdgeRoutes table, ServiceAuthProperties callers) {
        table.routes().forEach(route -> {
            if (route.authentication() == null || route.audience() == null) {
                throw new IllegalStateException(
                        "A route of the edge has no authentication class: " + route.method() + " " + route.path());
            }
        });
        boolean workload =
                table.routes().stream().anyMatch(route -> route.authentication() == EdgeAuthentication.WORKLOAD);
        if (workload && !table.legacyAllowed()) {
            throw new IllegalStateException("Legacy routes with workload tokens are for isolated sandboxes only");
        }
        this.table = table;
        this.legacy = workload ? new ServiceAuthFilter(callers) : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        EdgeRoute route = table.routes().stream()
                .filter(candidate -> candidate.method().equals(request.getMethod())
                        && candidate.path().matcher(path).matches())
                .findFirst()
                .orElse(null);
        if (route == null || route.authentication() == EdgeAuthentication.WORKLOAD) {
            if (legacy != null) {
                legacy.doFilter(request, response, chain);
            } else {
                refuse(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND", "Not found");
            }
            return;
        }
        String authority = request.getHeader("Host");
        String host = host(authority);
        if (host == null || !serves(route.audience(), host)) {
            refuse(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND", "Not found");
            return;
        }
        // A navigation back from a provider has no origin and no header; every other change has both.
        if (!"GET".equals(request.getMethod()) && route.authentication() != EdgeAuthentication.CALLBACK) {
            String origin = request.getHeader("Origin");
            if (origin == null
                    || !origin.equalsIgnoreCase(request.getScheme() + "://" + authority)
                    || !"1".equals(request.getHeader("Ebenyra-Request"))) {
                refuse(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "Not allowed from this page");
                return;
            }
        }
        var edge = new EdgeRequest(
                route.audience(),
                host,
                cookie(request, EdgeCookies.session(route.audience())),
                cookie(request, EdgeCookies.device(route.audience())),
                cookie(request, EdgeCookies.preLogin(route.audience())),
                request.getRemoteAddr());
        if ((route.authentication() == EdgeAuthentication.SESSION && edge.handle() == null)
                || (route.authentication() == EdgeAuthentication.CALLBACK && edge.browserToken() == null)) {
            refuse(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required");
            return;
        }
        request.setAttribute(EdgeRequest.ATTRIBUTE, edge);
        chain.doFilter(request, response);
    }

    private static String host(String authority) {
        if (authority == null) {
            return null;
        }
        var matcher = HOST.matcher(authority.toLowerCase(Locale.ROOT));
        return matcher.matches() ? matcher.group(1) : null;
    }

    private boolean serves(EdgeAudience audience, String host) {
        return switch (audience) {
            case STAFF -> host.equalsIgnoreCase(table.staffHost());
            case PARTNER -> host.equalsIgnoreCase(table.partnerHost());
            case PLAYER -> !host.equalsIgnoreCase(table.staffHost()) && !host.equalsIgnoreCase(table.partnerHost());
        };
    }

    /** The one well-formed cookie of this name; two of a name are none. */
    private static String cookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        String found = null;
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (name.equals(cookie.getName())) {
                    if (found != null || !TOKEN.matcher(cookie.getValue()).matches()) {
                        return null;
                    }
                    found = cookie.getValue();
                }
            }
        }
        return found;
    }

    private static void refuse(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        // The correlation id is restricted to a safe alphabet by CorrelationFilter.
        response.getWriter()
                .write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"correlationId\":\""
                        + MDC.get(CorrelationFilter.MDC_KEY) + "\",\"retryable\":false}");
    }
}
