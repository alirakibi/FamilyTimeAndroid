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

The workflow is versioned at [`ci/android.yml`](../ci/android.yml). It builds both flavors,
asserts the flavor split (`shell`=35, `legacy`=28) survived, self-tests
`tools/inspect_build.py` against synthetic payloads, and uploads the APKs.

It is **not** at `.github/workflows/android.yml` because GitHub rejects any push that creates a file
under that path unless the credential carries the **Workflows** permission, and the fine-grained
token used here is scoped to *Contents* only. To activate, in one commit:

```bash
# after adding "Workflows: Read and write" to the token (or using one that has it)
git mv ci/android.yml .github/workflows/android.yml
git commit -m "ci: activate the Android build workflow"
git push
```

Or create the file in the GitHub web editor and paste its contents — the web UI is not subject to
the token restriction.
