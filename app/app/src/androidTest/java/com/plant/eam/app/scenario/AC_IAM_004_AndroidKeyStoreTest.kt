@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.plant.eam.app.security.AndroidTerminalKeyStore
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.jupiter.api.DisplayName
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@DisplayName("AC-IAM-004 终端私钥在 Android Keystore 内生成且不可导出")
class AC_IAM_004_AndroidKeyStoreTest {
    @Test
    fun csrUsesNonExportableKeystoreKey() {
        val keys = AndroidTerminalKeyStore()
        val alias = "wp117-test-key"
        try {
            val csrPem = keys.createCsr(alias)
            assertNotNull(csrPem)
            assertNotNull(keys.publicKey(alias)?.encoded)
            assertNull(keys.privateKey(alias)?.encoded)
        } finally {
            keys.delete(alias)
        }
    }
}
