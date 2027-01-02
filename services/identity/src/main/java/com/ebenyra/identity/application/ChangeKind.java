package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.domain.Permission;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One sort of change of authority: who may ask, who may be the second person and what it does. */
interface ChangeKind {

    /** The state in which a change is judged. */
    record Request(UUID tenantId, Map<String, String> data, UUID requester, long epoch, UUID approver, Call call) {

        public Request {
            data = Map.copyOf(data);
        }

        UUID id(String name) {
            String value = data.get(name);
            return value == null ? null : UUID.fromString(value);
        }

        String text(String name) {
            return data.getOrDefault(name, "");
        }
    }

    /** What the command answers, and what is mailed after the commit. */
    record Result(Map<String, Object> answer, List<Mailer.Message> mail) {
        public Result {
            answer = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(answer));
            mail = List.copyOf(mail);
        }

        static Result done(Object... pairs) {
            Map<String, Object> answer = new java.util.LinkedHashMap<>();
            for (int i = 0; i < pairs.length; i += 2) {
                answer.put((String) pairs[i], pairs[i + 1]);
            }
            return new Result(answer, List.of());
        }
    }

    String name();

    /** The persons whose rows the change locks beside the actor. */
    Collection<UUID> subjects(UUID tenantId, Map<String, String> data);

    /** The tenants whose heads it locks and whose administrators it may touch; null stands for the platform. */
    default Collection<UUID> tenants(UUID tenantId, Map<String, String> data) {
        return java.util.Collections.singletonList(tenantId);
    }

    Permission.Risk risk();

    /**
     * Refuses a requester who may not ask this now.
     *
     * @return whether a second person is needed whatever the change does to the administrators
     */
    boolean judge(Request request);

    /** Refuses a second person who may not decide this. */
    void judgeSecond(Request request, UUID approver);

    Result apply(Request request);

    /** Protective changes are never refused for the administrators that remain, and need no second person for it. */
    default boolean protective(Request request) {
        return false;
    }

    /** Whether it creates or revives the use of an administrative grant in the tenant (D012-14). */
    default boolean revivesAdministration(Request request, UUID tenantId) {
        return false;
    }

    /** Whether a signed statement of the tenant recovery authority stands behind it in this tenant. */
    default boolean stated(Request request, UUID tenantId) {
        return false;
    }
}
