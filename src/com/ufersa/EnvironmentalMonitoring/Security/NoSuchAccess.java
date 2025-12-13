package com.ufersa.EnvironmentalMonitoring.Security;

/**
 * Exceção lançada quando um acesso não é permitido pela ACL
 */
public class NoSuchAccess extends Exception {

    public NoSuchAccess(String message) {
        super(message);
    }

    public NoSuchAccess(String message, Throwable cause) {
        super(message, cause);
    }
}

