package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.BoardService;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal board API of a book. */
@RestController
@RequestMapping("/internal/v1/board/events")
public class BoardController {

    private final BoardService boards;

    public BoardController(BoardService boards) {
        this.boards = boards;
    }

    public record BoardRequest(
            UUID tenantId,
            UUID bookId,
            EventBoard.Intent intent,
            Long expectedRevision,
            String idempotencyKey,
            String reason) {}

    @PostMapping("/{eventId}")
    public BoardService.Receipt set(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @PathVariable UUID eventId,
            @RequestBody BoardRequest request) {
        if (request.intent() == EventBoard.Intent.OFF_BOARD) {
            Directions.requireWithdraw(caller);
        } else {
            caller.require("board:write");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return boards.set(new BoardService.Command(
                scope,
                eventId,
                request.intent(),
                request.expectedRevision(),
                caller.name(),
                request.idempotencyKey(),
                request.reason(),
                Directions.by(originator)));
    }

    @GetMapping("/{eventId}")
    public BoardService.View view(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID eventId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("board:read");
        return boards.view(caller.scope(tenantId, bookId), eventId);
    }
}
