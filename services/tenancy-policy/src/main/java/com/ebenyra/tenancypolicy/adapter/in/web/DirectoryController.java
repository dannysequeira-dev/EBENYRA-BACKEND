package com.ebenyra.tenancypolicy.adapter.in.web;

import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.principal;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.DirectoryService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reads of other workloads: the directory and the publication fences. */
@RestController
@RequestMapping("/internal/v1/tenancy")
public class DirectoryController {

    private final DirectoryService directory;

    public DirectoryController(DirectoryService directory) {
        this.directory = directory;
    }

    @GetMapping("/directory")
    public DirectoryService.Page page(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(required = false) Long epoch,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(required = false) Long until) {
        return directory.page(principal(caller), epoch, after, until);
    }

    @GetMapping("/directory/books/{id}")
    public DirectoryService.Change book(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        return directory.book(principal(caller), id);
    }

    @GetMapping("/directory/chain")
    public DirectoryService.Link chain(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam long epoch, @RequestParam long number) {
        return directory.chain(principal(caller), epoch, number);
    }

    /** Each book is named as {@code tenantId/bookId}. */
    @GetMapping("/fences")
    public DirectoryService.Fences fences(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam("book") String[] books) {
        return directory.fences(
                principal(caller),
                List.of(books).stream().map(DirectoryController::scope).toList());
    }

    private static Scope scope(String value) {
        String[] parts = value.split("/", -1);
        try {
            if (parts.length == 2) {
                return new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1]));
            }
        } catch (IllegalArgumentException malformed) {
            // Refused below.
        }
        throw Problem.invalid("INVALID_REQUEST", "A book is named as tenantId/bookId");
    }
}
