package com.plant.eam.iam.api;

/** Verifies the authenticated account's current credential without exposing IAM storage. */
public interface CredentialVerificationApi {
    boolean verifyCurrentPassword(String password);
}
