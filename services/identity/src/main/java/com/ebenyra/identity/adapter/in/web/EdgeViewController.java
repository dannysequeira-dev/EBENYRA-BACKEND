package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.EdgeViews;
import com.ebenyra.infrastructure.platform.Caller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The reads of the edge that no person is judged by: the book of a host, and the scopes of a person of staff. */
@RestController
@RequestMapping("/internal/v1/identity")
public class EdgeViewController {

    public record HostRequest(String host) {}

    public record ScopesRequest(String handle) {}

    private final EdgeViews views;

    public EdgeViewController(EdgeViews views) {
        this.views = views;
    }

    @PostMapping("/hosts")
    public EdgeViews.HostBook host(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody HostRequest request) {
        require(caller);
        return views.host(request.host());
    }

    @PostMapping("/sessions/scopes")
    public EdgeViews.Scopes scopes(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody ScopesRequest request) {
        require(caller);
        return views.scopes(request.handle());
    }

    private static void require(Caller caller) {
        if (!caller.has("identity:edge")) {
            throw Problem.forbidden();
        }
    }
}
