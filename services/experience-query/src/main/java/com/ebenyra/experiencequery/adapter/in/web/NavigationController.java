package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.NavigationService;
import com.ebenyra.infrastructure.platform.Caller;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Player navigation of one book. */
@RestController
public class NavigationController {

    private final NavigationService navigation;

    public NavigationController(NavigationService navigation) {
        this.navigation = navigation;
    }

    @GetMapping("/v1/sports/navigation")
    public NavigationService.Navigation sports(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam UUID tenantId, @RequestParam UUID bookId) {
        return navigation.sports(scope(caller, tenantId, bookId));
    }

    @GetMapping("/v1/sports/{sportId}/competitions")
    public List<NavigationService.Competition> competitions(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID sportId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return navigation.competitions(scope(caller, tenantId, bookId), sportId);
    }

    @GetMapping("/v1/competitions/{competitionId}/seasons")
    public List<NavigationService.Season> seasons(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID competitionId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return navigation.seasons(scope(caller, tenantId, bookId), competitionId);
    }

    private static Scope scope(Caller caller, UUID tenantId, UUID bookId) {
        caller.require("experience:read");
        return caller.scope(tenantId, bookId);
    }
}
