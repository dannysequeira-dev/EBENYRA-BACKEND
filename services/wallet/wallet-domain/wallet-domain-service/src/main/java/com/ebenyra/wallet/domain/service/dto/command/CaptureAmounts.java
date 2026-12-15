package com.ebenyra.wallet.domain.service.dto.command;

import com.ebenyra.common.domain.money.Money;

/**
 * The amounts that a capture names. The rules that they must satisfy are those of the wallet, which the use case states
 * through {@code WalletCommandService.captureAmounts}.
 */
public record CaptureAmounts(Money capture, Money release, Money credit) {}
