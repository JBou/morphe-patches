package app.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    /** NZB Tarsier. Single APK (the .apk+ upload is a split bundle; patch the base APK). */
    val COMPATIBILITY_NZBTARSIER = Compatibility(
        name = "NZB Tarsier",
        packageName = "com.kroegerama.nzblnk",
        apkFileType = ApkFileType.APK,
        appIconColor = 0x8B4513,
        targets = listOf(
            // Version the patch was developed and verified against.
            AppTarget(version = "2.2.0"),
            // The fingerprint avoids most obfuscated names, so newer versions will likely work too.
            AppTarget(version = null, isExperimental = true),
        )
    )
}
