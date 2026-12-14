package com.ebenyra.wallet.domain.service.dto.command;

import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.valueobjects.CaptureTerms;

/** The amounts that a capture names: see {@link CaptureTerms}, whose rules they must satisfy. */
public record CaptureAmounts(Money capture, Money release, Money credit) {

    /** Refused when the command is stated, so that bad amounts are reported before anything stated after them. */
    public CaptureAmounts {
        new CaptureTerms(capture, release, credit);
    }
}
