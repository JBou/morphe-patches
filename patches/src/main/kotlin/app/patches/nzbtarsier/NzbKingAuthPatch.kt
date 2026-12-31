package app.patches.nzbtarsier

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.patches.shared.Constants.COMPATIBILITY_NZBTARSIER_2_2_0

private const val EXTENSION_CLASS = "Lapp/patches/extension/nzbtarsier/NzbKingAuth;"

/**
 * The multi-engine search dispatcher `Lrb;->a(NZBLnk, Continuation)Object`.
 * `d` selects the engine: 0 = Binsearch, 1 = NZBIndexBeta, 2 = NZBKing
 * (default branch). Matched by signature + the beta search URL it builds,
 * not by the obfuscated class name alone.
 */
internal object SearchDispatcherFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf(
        "Lcom/kroegerama/nzblnk/database/NZBLnk;",
        "Len;",
    ),
    filters = listOf(
        string("https://beta.nzbindex.com/api/search"),
    ),
    custom = { method, _ ->
        method.parameterTypes.firstOrNull()?.toString() ==
            "Lcom/kroegerama/nzblnk/database/NZBLnk;"
    },
)

/** SABnzbd server request builder `Ld41;->c(NZBLnk, URLInfo)Ln6;`. */
internal object SabTransmitFingerprint : Fingerprint(
    definingClass = "Ld41;",
    name = "c",
    returnType = "Ln6;",
    parameters = listOf(
        "Lcom/kroegerama/nzblnk/database/NZBLnk;",
        "Lqg1;",
    ),
)

/** NZBGet server request builder `Lgn0;->c(NZBLnk, URLInfo)Ln6;`. */
internal object NzbgetTransmitFingerprint : Fingerprint(
    definingClass = "Lgn0;",
    name = "c",
    returnType = "Ln6;",
    parameters = listOf(
        "Lcom/kroegerama/nzblnk/database/NZBLnk;",
        "Lqg1;",
    ),
)

@Suppress("unused")
val nzbKingAuthPatch = patch(
    name = "NZBKing auth",
    description = "Signs in to NZBKing (CSRF + login form, credentials from the " +
        "nzbking_username / nzbking_password settings) before searching, instead of " +
        "searching anonymously. Without credentials it searches anonymously like before.",
    default = true
) {
    compatibleWith(COMPATIBILITY_NZBTARSIER_2_2_0)

    dependsOn(nzbKingSettingsResourcePatch)

    extendWith("extensions/extension.mpe")

    execute {
        // Transmit hooks: for our marker URLs (nzbking-local://<token>) the
        // extension uploads the cached NZB file itself and returns a fake
        // successful request, so no URL ever reaches SABnzbd/NZBGet and the
        // app still logs the transmit as successful.
        SabTransmitFingerprint.methodOrNull?.addInstructions(
            0,
            """
            invoke-static {p1, p2}, $EXTENSION_CLASS->transmitSab(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            if-eqz v0, :sab_orig
            check-cast v0, Ln6;
            return-object v0
            :sab_orig
            """
        )
        NzbgetTransmitFingerprint.methodOrNull?.addInstructions(
            0,
            """
            invoke-static {p1, p2}, $EXTENSION_CLASS->transmitNzbget(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            if-eqz v0, :nzbget_orig
            check-cast v0, Ln6;
            return-object v0
            :nzbget_orig
            """
        )

        SearchDispatcherFingerprint.method.addInstructions(
            0,
            """
            iget v0, p0, Lrb;->d:I
            const/4 v1, 0x2
            if-eq v0, v1, :nzbking_auth
            goto :nzbking_done
            :nzbking_auth
            invoke-static {p1}, $EXTENSION_CLASS->search(Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            return-object v0
            :nzbking_done
            """
        )
    }
}
