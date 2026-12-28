package app.patches.nzbtarsier

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.patches.shared.Constants.COMPATIBILITY_NZBTARSIER

/**
 * PairIP (Google Play's app-protection wrapper) checks on startup that the app was installed from Play. A patched
 * APK is signed with a different key and sideloaded (or cloned to another package), so the check fails and
 * `LicenseActivity` shows "Something went wrong [...] Check that Google Play is enabled ...". PairIP keeps its
 * real class names, so these are stable anchors. Adapted from the community
 * `DisableLicenseCheckPatch` (kondratjev/morphe-patches), which covers all entry points.
 */
private object CheckLicenseFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseClient;",
    name = "checkLicense",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;"),
)

private object InitializeLicenseCheckFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseClient;",
    name = "initializeLicenseCheck",
)

private object LicenseContentProviderOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseContentProvider;",
    name = "onCreate",
    returnType = "Z",
)

private object LocalInstallerCheckFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseClient;",
    name = "performLocalInstallerCheck",
    returnType = "Z",
)

private object StartErrorDialogFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseClient;",
    name = "startErrorDialogActivity",
)

private object ScheduleAppShutdownFingerprint : Fingerprint(
    definingClass = "Lcom/pairip/licensecheck/LicenseClient;",
    name = "scheduleAppShutdown",
)

@Suppress("unused")
val allowSideloadPatch = patch(
    name = "Allow sideloading",
    description = "Stops the app sending you to the Play Store on startup because it wasn't installed from " +
        "Play. Needed for any patched build to open.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_NZBTARSIER)

    execute {
        // Never start the license check in the first place (entry via wrapped Application).
        CheckLicenseFingerprint.methodOrNull?.addInstruction(0, "return-void")

        // Second entry point, called directly by the content provider.
        InitializeLicenseCheckFingerprint.methodOrNull?.addInstruction(0, "return-void")

        // Report the provider as loaded without starting any check.
        LicenseContentProviderOnCreateFingerprint.methodOrNull?.apply {
            addInstruction(0, "const/4 v0, 0x1")
            addInstruction(1, "return v0")
        }

        // Pass the local installer check even when not installed from Play Store.
        LocalInstallerCheckFingerprint.methodOrNull?.apply {
            addInstruction(0, "const/4 v0, 0x1")
            addInstruction(1, "return v0")
        }

        // Never launch the license error dialog, no matter which sub-check failed.
        StartErrorDialogFingerprint.methodOrNull?.addInstruction(0, "return-void")

        // Never kill the app after a silently failed check.
        ScheduleAppShutdownFingerprint.methodOrNull?.addInstruction(0, "return-void")
    }
}
