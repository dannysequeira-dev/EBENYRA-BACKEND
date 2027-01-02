package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.HistoryQuery;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.Priced;
import com.ebenyra.tradingoperations.domain.Transition;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InstructionStore {

    /** False when the key is taken already. */
    boolean insert(Scope scope, Instruction instruction, Attribution by);

    /** The reference of the person behind the instruction, if there is one. */
    Optional<String> originator(UUID instructionId);

    /** Records that it ended because waiting for authority or for the publication fence had its end. */
    void endedWaiting(Scope scope, UUID instructionId);

    /** Prices of recent instructions of the profile and event that ended so and were never on offer. */
    List<Priced> abandoned(Scope scope, UUID profileId, UUID eventId);

    Optional<Instruction> byKey(Scope scope, String idempotencyKey);

    Optional<Instruction> byId(Scope scope, UUID id);

    /** Writes the decision of an instruction that is still RECEIVED; false when another one was first. */
    boolean decide(Scope scope, Instruction instruction, String actor);

    /** Instructions that name the market, oldest first, after the given one. */
    List<Instruction> history(Scope scope, HistoryQuery query, int limit);

    /** States recorded at or after {@code since} and after the sequence, in sequence order. */
    List<Transition> transitions(Scope scope, Instant since, long after, int limit);

    /** Writes the outcome of an instruction that waits for its publication; false when another one was first. */
    boolean settle(Scope scope, Instruction instruction, String actor);

    /** The last instruction of the profile and event that was published. */
    Optional<Instruction> lastApplied(Scope scope, UUID profileId, UUID eventId);

    record Open(Scope scope, Instruction instruction) {}

    /** Instructions that are to be published and are not settled, of every scope, oldest first. */
    List<Open> unsettled(int limit);

    /** The current main line of a family, if it ever had one. */
    Optional<MainLine> mainLine(Scope scope, UUID profileId, UUID eventId, String familyId);

    /** The current main line of every family of the profile on the event. */
    List<MainLine> mainLines(Scope scope, UUID profileId, UUID eventId);

    void add(Scope scope, MainLine mainLine);

    /** The control row of the profile and event, locked until the transaction ends. */
    EventControl control(Scope scope, UUID profileId, UUID eventId);

    /** Writes the control row that was locked. */
    void control(Scope scope, UUID profileId, UUID eventId, EventControl control);
}
