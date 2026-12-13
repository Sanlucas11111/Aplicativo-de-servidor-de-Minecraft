package com.minehost.bedrock.core.runtime

import android.content.Context
import android.os.Build
import java.io.File

class NativeBinaryLocator(private val context: Context) {

    private val nativeDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    fun engineBinary(): File? = findBinary("libminehost_engine.so")

    fun frpcBinary(): File? = findBinary("libfrpc.so")

    fun playitBinary(): File? = findBinary("libplayit.so")

    fun isPlayitSupportedOnThisDevice(): Boolean {
        val bin = playitBinary() ?: return false
        return bin.exists() && bin.canExecute() && Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
    }

    fun nativeDirPath(): String = nativeDir.absolutePath

    private fun findBinary(name: String): File? {
        val file = File(nativeDir, name)
        return if (file.exists() && file.length() > 0L) file else null
    }
}
