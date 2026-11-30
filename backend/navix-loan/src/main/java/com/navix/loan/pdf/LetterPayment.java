package com.navix.loan.pdf;

import java.time.LocalDate;

/**
 * One verified payment as a borrower letter lists it under "Payments received".
 *
 * @param mode      how it was paid, as the borrower reads it ("Bank transfer", "UPI", …)
 * @param reference the bank / gateway reference, or {@code null} when none was recorded
 */
public record LetterPayment(LocalDate paidOn, String mode, String reference, long amountPaise) {
}
