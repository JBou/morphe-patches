package app.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    /**
     * NZB Tarsier. Single APK (the .apk+ upload is a split bundle; patch the base APK).
     * Used by the PairIP license patch, whose anchors are the non-obfuscated
     * PairIP class/method names, so it applies across versions.
     */
    val COMPATIBILITY_NZBTARSIER = Compatibility(
        name = "NZB Tarsier",
        packageName = "com.kroegerama.nzblnk",
        apkFileType = ApkFileType.APK,
        appIconColor = 0x8B4513,
        targets = listOf(
            AppTarget(version = "2.2.0"),
            AppTarget(version = "2.3.0"),
            // PairIP keeps its real class names, so newer versions will likely work too.
            AppTarget(version = null, isExperimental = true),
        )
    )

    /**
     * NZBKing auth workaround — only needed (and only fingerprinted) for 2.2.0.
     * Since 2.3.0 the app ships native NZBKing account login + authenticated NZB download,
     * and its engine classes were renamed, so intentionally no experimental target.
     */
    val COMPATIBILITY_NZBTARSIER_2_2_0 = Compatibility(
        name = "NZB Tarsier",
        packageName = "com.kroegerama.nzblnk",
        apkFileType = ApkFileType.APK,
        appIconColor = 0x8B4513,
        targets = listOf(
            AppTarget(version = "2.2.0"),
        )
    )
}
