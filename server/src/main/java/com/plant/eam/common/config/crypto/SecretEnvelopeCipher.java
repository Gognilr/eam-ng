package com.plant.eam.common.config.crypto;

import com.plant.eam.common.api.SecretEnvelopeApi;
import org.springframework.stereotype.Component;

@Component
public final class SecretEnvelopeCipher implements SecretEnvelopeApi {

    private final SensitiveFieldCipher cipher;

    public SecretEnvelopeCipher(SensitiveFieldCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public String encrypt(String plaintext) {
        return cipher.encrypt(plaintext);
    }

    @Override
    public String decrypt(String envelope) {
        return cipher.decrypt(envelope);
    }
}
