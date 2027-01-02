package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.Fence;
import java.util.Optional;

public interface FenceStore {

    Optional<Fence> find(Scope scope);

    /** The fence of the book, locked until the transaction ends. */
    Optional<Fence> lock(Scope scope);

    /** Keeps the first statement of a book, or moves the one that is held forward. */
    void save(Scope scope, Fence fence);
}
