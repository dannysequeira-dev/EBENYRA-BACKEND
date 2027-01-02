package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.BookAccess;
import java.util.Locale;

/** Where a person is: the staff host of the platform, or the host of a brand with its book. */
record Place(String host, BookAccess access) {

    /** @param host null for staff */
    static Place of(Directory directory, String host) {
        if (host == null) {
            return new Place(null, null);
        }
        String name = host.toLowerCase(Locale.ROOT);
        return new Place(name, directory.resolve(name).orElseThrow(Refusals::notAllowed));
    }

    Audience audience() {
        return access == null ? Audience.STAFF : Audience.PLAYER;
    }

    /** The realm, within a writing transaction. A realm of another tenant denies. */
    Subjects.Realm realm(Subjects subjects) {
        return access == null
                ? subjects.staffRealm()
                : subjects.playerRealm(access.realmId(), access.tenantId()).orElseThrow(Refusals::notAllowed);
    }
}
