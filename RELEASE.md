# Release Flow

How releases for this Morphe patch bundle work: branches, automation,
channels in Morphe Manager, and the known pitfalls.

## Repositories & automation

- **Code host:** GitHub — https://github.com/JBou/morphe-patches (public)
- **Automation:** semantic-release (`.releaserc`) driven by GitHub Actions
  (`.github/workflows/release.yml`, runs on every push)
- Plugins: commit-analyzer, release-notes, `@MorpheApp/changelog`
  (writes `patches-bundle.json`), gradle-semantic-release-plugin (builds the
  `.mpp`), `@semantic-release/exec` (patch list + README generation),
  `@semantic-release/git` (commits version files back), `@semantic-release/github`
  (creates the Release with the `.mpp` asset), backmerge plugin (`main` → `dev`)

## Branches & channels

| Branch | Channel | Type | Morphe Manager |
|---|---|---|---|
| `main` | stable | full releases (`v1.2.3`) | source without prerelease |
| `dev` | prerelease | `v1.3.0-dev.1`, … | same source with **Use prerelease** enabled |

- Work in progress goes to `dev`; only merge tested changes to `main`.
- After a stable release on `main`, the backmerge plugin rebases `dev` onto
  `main` so `dev` never falls behind. **Never commit directly to `dev`
  except via feature work** — and never let `dev` diverge with its own
  version-file commits, or the backmerge rebase conflicts (see Pitfalls).

## Commit rules (what triggers a release)

Conventional Commits drive the version bump (see `.releaserc`):

| Commit prefix | Bump | Example |
|---|---|---|
| `feat:` | minor | `feat: add NZBKing auth patch` |
| `fix:` | patch | `fix: correct fingerprint for v2.2.0` |
| `perf:`, `bump:` | patch | |
| `docs:`, `chore:`, `refactor:` (no rule) | **no release** | `docs: update release flow` |

Breaking changes (`feat!:` or `BREAKING CHANGE:` in body) → major bump.

## What happens on push

### Push to `main` (stable)

1. GitHub Actions: checkout (full history), JDK 21, Node, `npm install`
2. semantic-release analyzes commits since the last tag
3. Gradle builds `patches/build/libs/patches-<version>.mpp`
   (runs `:patches:build` + `generatePatchesList`)
4. `@MorpheApp/changelog` writes `patches-bundle.json` (version, download URL)
5. Patch list + README patch table are regenerated (`.github/scripts/generate_patches_readme.py`)
6. Version files are committed back as `chore: Release vX.Y.Z [skip ci]`
   (`CHANGELOG.md`, `gradle.properties`, `patches-bundle.json`, `patches-list.json`, `README.md`)
7. GitHub Release `vX.Y.Z` is created with the `.mpp` as asset
8. Backmerge: `dev` is rebased onto `main`

### Push to `dev` (prerelease)

Same flow, but semantic-release creates a **pre-release** (`vX.Y.Z-dev.N`)
and Morphe Manager only picks it up for sources with prerelease enabled.

### Pushes without a releasable commit (e.g. `docs:`)

No release. The workflow instead runs `./gradlew :patches:buildAndroid clean`
to verify everything still compiles.

## Manual / local build (no release)

Prerequisite: JDK 21, Android SDK, and a GitHub token with `read:packages`
as `gpr.user` / `gpr.key` in `~/.gradle/gradle.properties`
(in CI, `GITHUB_TOKEN` is used automatically).

```
./gradlew buildAndroid
```

Result: `patches/build/libs/patches-*.mpp` — load it directly in
Morphe Manager via **Patch-Quelldateien auswählen** (no release needed).

Try patches against a real APK without publishing:

```
./gradlew tryPatches -Papk=<file.apk> -Ppkg=<package>
```

## Morphe Manager: consuming the channels

- **Stable:** add source `https://github.com/JBou/morphe-patches`
- **Dev:** same source with **Use prerelease** enabled (or a second source
  entry for the dev channel) — Manager then reads `patches-bundle.json`
  from the `dev` branch / latest prerelease.
- Experimental patches inside a bundle are declared per app with
  `AppTarget(version = null, isExperimental = true)` in
  `patches/src/main/kotlin/app/patches/shared/Constants.kt`
  (see `COMPATIBILITY_NZBTARSIER`).

## Pitfalls (already hit — check here first)

1. **`gradlew` not executable** → `spawn ./gradlew EACCES`.
   Fix: `git update-index --chmod=+x gradlew` and commit the mode change.
2. **Missing `package-lock.json`** → Node setup fails
   (`cache: npm` requires a lock file). Keep it committed and in sync
   with `package.json` (`npm install` locally when dependencies change).
3. **Backmerge conflicts** → run succeeds in creating the release but jobs
   ends red (mails!). Cause: `dev` diverged from `main` (own version commits).
   Fix: reset `dev` to `main`:
   `git push origin origin/main:dev --force`
   afterwards `dev` must be a clean fast-forward base again.
4. **Release exists but run is red** → almost always the backmerge step
   (step 8 above). The release itself is fine; check the run log tail.
5. **Plugin resolution failures** (`app.morphe.patches` not found) →
   GitHub Packages auth: in CI the `GITHUB_TOKEN` env is used
   (`settings.gradle.kts` falls back to it); locally set `gpr.user`/`gpr.key`.

## Version files owned by automation

Do not hand-edit these — semantic-release + the Gradle tasks rewrite them
on every release:

- `CHANGELOG.md`
- `patches-bundle.json` (download URL Morphe Manager reads)
- `patches-list.json`
- `README.md` (patch table between `<!-- PATCHES_START -->` / `<!-- PATCHES_END -->`)
- `gradle.properties` (`version =`)
