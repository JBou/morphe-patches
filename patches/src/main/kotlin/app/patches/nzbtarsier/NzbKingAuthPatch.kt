package app.patches.nzbtarsier

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.patches.shared.Constants.COMPATIBILITY_NZBTARSIER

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

@Suppress("unused")
val nzbKingAuthPatch = patch(
    name = "NZBKing auth",
    description = "Signs in to NZBKing (CSRF + login form, credentials from the " +
        "nzbking_username / nzbking_password settings) before searching, instead of " +
        "searching anonymously. Without credentials it searches anonymously like before.",
    default = true
) {
    compatibleWith(COMPATIBILITY_NZBTARSIER)

    dependsOn(nzbKingSettingsResourcePatch)

    extendWith("extensions/extension.mpe")

    execute {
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
