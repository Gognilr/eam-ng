package com.plant.eam.common.api;

/** Encrypts file bytes for storage and authenticates them when reading. */
public interface FileContentApi {

    byte[] encrypt(byte[] plaintext);

    byte[] decrypt(byte[] envelope);
}
