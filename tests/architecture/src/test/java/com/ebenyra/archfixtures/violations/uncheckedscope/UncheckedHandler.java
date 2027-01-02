package com.ebenyra.archfixtures.violations.uncheckedscope;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import org.springframework.web.bind.annotation.RestController;

/** A handler that trusts whatever tenant its body names. */
@RestController
public class UncheckedHandler {

    public Object read(DelegatedContext context) {
        return context.scope();
    }
}
