# Publishing this repository

The history in this repo is already linear and logically split — one commit per subsystem:

```
56ffaa8 chore: scaffold Android project with shell and legacy flavors
d96110b feat: device profiling and off-screen GPU probe
24d813e feat: static build inspector for folders and zip payloads
8709566 feat: hardened zip import and game storage
15c68c4 feat: pre-flight compatibility rule engine
0aebd49 feat: launch pipeline and foreground session service
7387090 feat: single-screen launcher UI, manifest and resources
61f3ba3 feat(tools): host-side build inspector
765308f ci: build both flavors, verify manifests and self-test the inspector
3cfd6e8 docs: architecture, compatibility analysis, runtime-pack contract, research baseline
```

Target remote: `https://github.com/alirakibi/FamilyTime`

> Create the repository **empty** (no README, no .gitignore, no licence) so the first push is a
> plain fast-forward. Anonymous `GET /repos/alirakibi/FamilyTime` currently returns `404`, which
> means one of: the repo does not exist yet, or it is private.

---

## Route A — push with a token (one command)

Create a **fine-grained** personal access token: *Settings → Developer settings → Personal access
tokens → Fine-grained tokens*. Scope it to this single repository with **Contents: Read and write**
only, and set the shortest expiry you can live with.

```bash
cd /path/to/FamilyTime
git remote add origin https://github.com/alirakibi/FamilyTime.git
git push -u origin main
# when prompted: username = alirakibi, password = <the token>
```

To avoid the prompt writing the token into `.git/config`, push with a one-shot header instead:

```bash
git -c credential.helper= \
    push https://alirakibi:<TOKEN>@github.com/alirakibi/FamilyTime.git main
```

Never commit a token, and revoke it the moment the push lands.

## Route B — push from a machine that already has credentials

```bash
git clone /path/to/FamilyTime.bundle FamilyTime
cd FamilyTime
git remote set-url origin https://github.com/alirakibi/FamilyTime.git
git push -u origin main
```

`FamilyTime.bundle` is a single-file copy of the whole history (`git bundle create … --all`).
It is also possible to start from a fresh clone of the empty remote and pull the bundle in:

```bash
git pull /path/to/FamilyTime.bundle main
```

## Route C — no git at all

Download the repository as an archive, unzip it, and use GitHub's **Add file → Upload files** in the
browser, dragging the contents of the folder (not the folder itself) into the page. This loses the
commit history — use it only as a last resort.

---

## After the first push

CI (`.github/workflows/android.yml`) runs on every push to `main` and publishes both APKs as
artifacts. Keep subsequent work incremental: one commit per subsystem, and let CI prove each one
still assembles.

Useful local check before pushing:

```bash
./gradlew assembleDebug
python3 tools/inspect_build.py some-build.zip    # exit 0 == recognised Unity layout
```

---

## CI

The workflow lives at [`.github/workflows/android.yml`](../.github/workflows/android.yml); there is no
second copy under `ci/`. It runs on every push and pull request to `main`.

**What it does today**

1. `actions/checkout@v4`, then JDK 17 (Temurin) via `actions/setup-java@v4` with the Gradle cache.
2. `chmod +x gradlew`, then `./gradlew assembleDebug`.
3. `actions/upload-artifact@v4` with `path: app/build/outputs/apk/debug/*.apk`.

**Why the build mirrors its APKs**

The module has two product flavors, so AGP writes the APKs to
`app/build/outputs/apk/<flavor>/debug/app-<flavor>-debug.apk`. The flavor-less path
`app/build/outputs/apk/debug/` is where an older workflow convention looks, and a glob that matches
nothing only *warns* in `upload-artifact@v4` — the job stays green and the artifact is silently
empty. `collectDebugApks` (in `app/build.gradle.kts`, wired as `finalizedBy` on `assembleDebug`)
therefore copies every flavor's debug APK into `app/build/outputs/apk/debug/` as well. Both paths
then contain the same two APKs and the upload cannot come up empty.

**Preferred workflow (staged, not yet deployed)**

The cleaner variant drops the mirror requirement by using a single glob that matches both flavors:

```yaml
- name: Upload debug APKs
  uses: actions/upload-artifact@v4
  with:
    name: familytime-debug-apk
    path: app/build/outputs/apk/*/debug/*.apk
    if-no-files-found: error
```

`if-no-files-found: error` turns any future path change into a red build instead of a warning. That
version also installs the SDK explicitly, runs `test` and `lint` first, and asserts the flavor split
(`shell` → `targetSdk 35`, `legacy` → `targetSdk 28`).

It is staged on the local branch `ci-workflow-fix` because GitHub refuses any push that creates or
updates a file under `.github/workflows/` unless the credential carries the **Workflows** permission
(Read and write). Editing the file in the GitHub web editor is not subject to that restriction, so
either paste it there, or use a token with *Contents: Read and write* **and** *Workflows: Read and
write* and push the branch.
