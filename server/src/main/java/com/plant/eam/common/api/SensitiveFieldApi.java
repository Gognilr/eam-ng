package com.plant.eam.common.api;

/** Protects sensitive business fields without exposing key handling to consuming modules. */
public interface SensitiveFieldApi {

    ProtectedValue protect(String plaintext);

    String decrypt(String envelope);

    String mask(String value);

    record ProtectedValue(String encrypted, String hash, String masked) {}
}
