package com.plant.eam.common.config.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileContentCipherTest {

    @TempDir Path temporaryDirectory;

    @Test
    void encryptsAndAuthenticatesFileContent() throws Exception {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        Path keyPath = temporaryDirectory.resolve("master.key");
        Files.write(keyPath, key);
        Arrays.fill(key, (byte) 0);

        FileContentCipher cipher = new FileContentCipher(keyPath.toString());
        byte[] plaintext = "资格证明验收内容".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] envelope = cipher.encrypt(plaintext);

        assertThat(envelope).startsWith(new byte[] {'E', 'A', 'M', 'F', 1});
        assertThat(envelope).isNotEqualTo(plaintext);
        assertThat(cipher.decrypt(envelope)).containsExactly(plaintext);

        byte[] tampered = envelope.clone();
        tampered[tampered.length - 1] ^= 1;
        assertThatIllegalStateException().isThrownBy(() -> cipher.decrypt(tampered));
    }
}
