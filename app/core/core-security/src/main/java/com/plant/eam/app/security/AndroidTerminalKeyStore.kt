package com.plant.eam.app.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder
import java.io.StringWriter
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.security.auth.x500.X500Principal

class AndroidTerminalKeyStore {
    fun createCsr(alias: String): String {
        require(alias.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "终端密钥别名无效" }
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(alias)) {
            val generator = KeyPairGenerator.getInstance("EC", ANDROID_KEY_STORE)
            generator.initialize(
                KeyGenParameterSpec
                    .Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(false)
                    .build(),
            )
            generator.generateKeyPair()
        }
        val certificate = keyStore.getCertificate(alias) ?: error("Android Keystore 公钥缺失")
        val privateKey = keyStore.getKey(alias, null) as? PrivateKey ?: error("Android Keystore 私钥缺失")
        val builder = JcaPKCS10CertificationRequestBuilder(X500Name("CN=EAM Terminal Request"), certificate.publicKey)
        val signer = AndroidKeyStoreContentSigner(privateKey)
        val csr = builder.build(signer)
        return StringWriter().also { writer -> JcaPEMWriter(writer).use { it.writeObject(csr) } }.toString()
    }

    fun privateKey(alias: String): PrivateKey? = loadKeyStore().getKey(alias, null) as? PrivateKey

    fun publicKey(alias: String) = loadKeyStore().getCertificate(alias)?.publicKey

    fun installCertificateChain(
        alias: String,
        chain: List<X509Certificate>,
    ) {
        require(chain.isNotEmpty()) { "设备证书链不能为空" }
        val keyStore = loadKeyStore()
        val privateKey = keyStore.getKey(alias, null) as? PrivateKey ?: error("Android Keystore 私钥缺失")
        val generatedPublicKey = keyStore.getCertificate(alias)?.publicKey ?: error("Android Keystore 公钥缺失")
        require(
            chain
                .first()
                .publicKey.encoded
                .contentEquals(generatedPublicKey.encoded),
        ) { "签发证书公钥与本地密钥不匹配" }
        require(chain.first().basicConstraints < 0) { "终端证书不得拥有 CA 权限" }
        keyStore.setKeyEntry(alias, privateKey, null, chain.toTypedArray())
    }

    fun delete(alias: String) {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        check(!keyStore.containsAlias(alias)) { "Android Keystore 终端密钥无法清除" }
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    private class AndroidKeyStoreContentSigner(
        private val privateKey: PrivateKey,
    ) : ContentSigner {
        private val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(privateKey) }
        private val buffer = java.io.ByteArrayOutputStream()

        override fun getAlgorithmIdentifier() = DefaultSignatureAlgorithmIdentifierFinder().find("SHA256withECDSA")

        override fun getOutputStream(): java.io.OutputStream =
            object : java.io.OutputStream() {
                override fun write(value: Int) {
                    buffer.write(value)
                }

                override fun write(
                    bytes: ByteArray,
                    offset: Int,
                    length: Int,
                ) {
                    buffer.write(bytes, offset, length)
                }
            }

        override fun getSignature(): ByteArray {
            signature.update(buffer.toByteArray())
            return signature.sign()
        }
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
    }
}

class AndroidTerminalKeyMaterialPort(
    private val keyStore: AndroidTerminalKeyStore = AndroidTerminalKeyStore(),
) : TerminalKeyMaterialPort {
    override fun createCsr(alias: String): TerminalCsr =
        TerminalCsr(
            pem = keyStore.createCsr(alias),
            publicKey = requireNotNull(keyStore.publicKey(alias)) { "Android Keystore 公钥缺失" },
        )

    override fun install(
        alias: String,
        chain: List<X509Certificate>,
    ) = keyStore.installCertificateChain(alias, chain)

    override fun delete(alias: String) = keyStore.delete(alias)
}
