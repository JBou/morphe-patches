# Morphe Patches

Personal Morphe patches. For my own personal use only. Use at your own risk.

Add this repository as a patch source in Morphe Manager:

```
https://github.com/JBou/morphe-patches
```

## Patches

<!-- PATCHES_START EXPANDED -->
> **[v1.0.2](https://github.com/JBou/morphe-patches/releases/tag/v1.0.2)**&nbsp;&nbsp;•&nbsp;&nbsp;`main`&nbsp;&nbsp;•&nbsp;&nbsp;2 patches total
<details open>
<summary>📦 NZB Tarsier&nbsp;&nbsp;•&nbsp;&nbsp;2 patches</summary>
<br>

**Package name:** `com.kroegerama.nzblnk`

**🎯 Supported versions:**

| 2.2.0 |
| :---: |

| 💊&nbsp;Patch | 📜&nbsp;Description | ⚙️&nbsp;Options |
|----------|----------------|-----------|
| [Allow sideloading](#allow-sideloading) | Stops the app sending you to the Play Store on startup because it wasn't installed from Play. Needed for any patched build to open. |  |
| [NZBKing auth](#nzbking-auth) | Signs in to NZBKing (CSRF + login form, credentials from the nzbking_username / nzbking_password settings) before searching, instead of searching anonymously. Without credentials it searches anonymously like before. |  |

</details>

<!-- PATCHES_END -->

## Build

Needs JDK 21, the Android SDK, and a GitHub token with `read:packages` set as `gpr.user` / `gpr.key`
in `~/.gradle/gradle.properties`.

```
./gradlew buildAndroid
```

The bundle ends up in `patches/build/libs/patches-*.mpp`. Load it in Morphe Manager or Morphe Desktop.

Releases are created automatically by semantic-release (see `.releaserc` and
`.github/workflows/release.yml`), publishing `patches-<version>.mpp` as a release asset
and updating `patches-bundle.json`, `patches-list.json` and this README.

## License

[GPLv3](LICENSE). Built from the [Morphe patches template](https://github.com/MorpheApp/morphe-patches-template).

