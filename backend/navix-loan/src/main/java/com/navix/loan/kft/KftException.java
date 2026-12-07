package com.navix.loan.kft;

/** A failed KFT call. {@code code} is safe to store and show staff; the message never carries a token or secret. */
public class KftException extends RuntimeException {

    private final String code;

    public KftException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
