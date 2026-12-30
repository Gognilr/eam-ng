package com.plant.eam.app.network

import android.content.Context
import com.plant.eam.app.BuildConfig
import com.plant.eam.app.generated.api.AssetScanControllerApi
import com.plant.eam.app.generated.api.FieldrunApi
import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.api.HazardApi
import com.plant.eam.app.generated.api.InspectionApi
import com.plant.eam.app.generated.api.MaintApi
import com.plant.eam.app.generated.api.MobileAuthControllerApi
import com.plant.eam.app.generated.api.MobileContractorApi
import com.plant.eam.app.generated.api.MobileDeviceControllerApi
import com.plant.eam.app.generated.api.MobileKnowledgeApi
import com.plant.eam.app.generated.api.MobileSyncControllerApi
import com.plant.eam.app.generated.api.VerificationControllerApi
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.security.EnrollmentTrustConfig
import com.plant.eam.app.security.TerminalRegistration
import retrofit2.Retrofit

data class AppApiBundle(
    val devices: MobileDeviceControllerApi,
    val auth: MobileAuthControllerApi,
    val sync: MobileSyncControllerApi,
    val files: FileUploadControllerApi,
    val assetScan: AssetScanControllerApi,
    val verification: VerificationControllerApi,
    val inspection: InspectionApi,
    val maint: MaintApi,
    val fieldRun: FieldrunApi,
    val hazard: HazardApi,
    val library: MobileKnowledgeApi,
    val contractor: MobileContractorApi,
)

/** 所有生成客户端共用相同的 HTTPS origin、私有根和可选终端 mTLS 身份。 */
class AppApiFactory(
    private val clients: TrustedHttpClientFactory = TrustedHttpClientFactory(),
) {
    fun forEnrollment(context: Context): AppApiBundle {
        val trust = DeploymentTrustConfigProvider.load(context, BuildConfig.EAM_API_ORIGIN)
        return create(trust, clientKeyAlias = null, accessToken = { null })
    }

    fun forRegisteredTerminal(
        context: Context,
        registration: TerminalRegistration,
        accessToken: () -> String?,
    ): AppApiBundle {
        val trust = DeploymentTrustConfigProvider.load(context, BuildConfig.EAM_API_ORIGIN)
        return create(trust, registration.keyAlias, accessToken)
    }

    fun create(
        trust: EnrollmentTrustConfig,
        clientKeyAlias: String?,
        accessToken: () -> String?,
    ): AppApiBundle {
        val baseUrl = clients.trustedBaseUrl(trust.apiOrigin)
        val httpClient =
            clients
                .create(
                    trust,
                    clientKeyAlias = clientKeyAlias,
                    requireClientCertificate = clientKeyAlias != null,
                ).newBuilder()
                .addInterceptor(OriginBoundAuthInterceptor(trust.apiOrigin, accessToken))
                .build()
        val retrofit =
            Retrofit
                .Builder()
                .baseUrl(baseUrl)
                .client(httpClient)
                .addConverterFactory(ByteArrayRequestBodyConverterFactory())
                .addConverterFactory(KotlinxJsonConverterFactory(Serializer.kotlinxSerializationJson))
                .build()
        return AppApiBundle(
            devices = retrofit.create(MobileDeviceControllerApi::class.java),
            auth = retrofit.create(MobileAuthControllerApi::class.java),
            sync = retrofit.create(MobileSyncControllerApi::class.java),
            files = retrofit.create(FileUploadControllerApi::class.java),
            assetScan = retrofit.create(AssetScanControllerApi::class.java),
            verification = retrofit.create(VerificationControllerApi::class.java),
            inspection = retrofit.create(InspectionApi::class.java),
            maint = retrofit.create(MaintApi::class.java),
            fieldRun = retrofit.create(FieldrunApi::class.java),
            hazard = retrofit.create(HazardApi::class.java),
            library = retrofit.create(MobileKnowledgeApi::class.java),
            contractor = retrofit.create(MobileContractorApi::class.java),
        )
    }
}
