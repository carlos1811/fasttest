package com.fasttest.util;

public final class FtException extends Exception {
    public FtException(String message) {
        super(message);
    }

    public FtException(String message, Throwable cause) {
        super(message, cause);
    }
}
