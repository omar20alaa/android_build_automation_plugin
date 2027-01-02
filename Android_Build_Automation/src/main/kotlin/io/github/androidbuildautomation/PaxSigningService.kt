
package io.github.androidbuildautomation

import java.io.File

class PaxSigningService(
    private val authentication: PaxAuthentication
) {
    fun sign(apkFile: File): File {
        require(apkFile.exists() && apkFile.isFile) {
            "APK file does not exist: ${apkFile.absolutePath}"
        }

        authentication.login()

        val signId = authentication.submitSignature(apkFile)

        return authentication.downloadSignedApk(signId, apkFile)
    }
}
