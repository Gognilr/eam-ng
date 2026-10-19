package com.plant.eam.common.api;

/** Encrypts and decrypts integration credentials with the configured master key. */
public interface SecretEnvelopeApi {

    String encrypt(String plaintext);

    String decrypt(String envelope);
}
