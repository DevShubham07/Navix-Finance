package com.navix.common.collections;

import java.time.Instant;
import java.util.UUID;

/**
 * The operative approved settlement on a loan, as the settlement letter states it: which settlement,
 * the agreed full-and-final figure (integer paise) and when the Collection Head approved it.
 */
public record ApprovedSettlement(UUID settlementId, long amountPaise, Instant approvedAt) {
}
