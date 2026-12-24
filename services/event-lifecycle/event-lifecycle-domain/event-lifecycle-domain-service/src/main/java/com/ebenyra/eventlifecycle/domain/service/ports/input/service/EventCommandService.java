package com.ebenyra.eventlifecycle.domain.service.ports.input.service;

import com.ebenyra.eventlifecycle.domain.service.dto.command.ChangeStatus;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CommandContext;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CreateEvent;
import com.ebenyra.eventlifecycle.domain.service.dto.command.RelateEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.command.Reschedule;
import com.ebenyra.eventlifecycle.domain.service.dto.response.CommandReply;

/** Manual maintenance of fixtures. Every accepted command is one local transaction. */
public interface EventCommandService {

    CommandReply create(CommandContext context, CreateEvent command);

    CommandReply changeStatus(CommandContext context, ChangeStatus command);

    CommandReply reschedule(CommandContext context, Reschedule command);

    CommandReply relate(CommandContext context, RelateEvents command);
}
