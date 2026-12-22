# Fabric mod template (multi-Minecraft-version)

A scaffold for a **client-side Fabric mod** wired for multiple Minecraft versions.
Run `./tools.sh setup` once and it becomes your project.

## What's included

- **Gradle + Fabric Loom build** — `build.gradle`, `settings.gradle`,
  `gradle.properties`, the Gradle wrapper, Java 25 toolchain.
- **Cloth Config + Mod Menu** — `ModConfig` (an AutoConfig example option) exposed
  through Mod Menu via `ModMenuIntegration`; deps and repos already declared.
- **Decompiled-source workflow** — `mc_decompiled/` and `fabric_decompiled/` with
  `setup.sh` fetchers and `.index/` + `.knowledge/` note conventions (see each
  `_GUIDE.txt`). `mc_decompiled/setup.sh` downloads the Minecraft client jar and
  decompiles it with CFR; `fabric_decompiled/setup.sh` clones the fabric-api sources
  at the matching tag. Both write to a gitignored `sources/` dir.
- **CI/CD pipeline** — `.github/workflows/`, all gated on the `.github/active`
  flag (ships as `false` so the unconfigured template repo stays quiet;
  `./tools.sh setup_publish` flips it to `true`):
  - `build.yml` — builds + uploads artifacts on every push/PR.
  - `version-guard.yml` — blocks merging a duplicate version into `*-main`
    (skipped for `[skip publish]` PRs).
  - `publish.yml` — on push to `*-main`, publishes to Modrinth + CurseForge +
    GitHub Releases (skipped for `[skip publish]` commits).
  - `.github/rulesets/protect-main-branches.json` — the branch-protection ruleset.
  - `scripts/release.sh` — one-shot release driver (`--skip-publish` to promote
    without releasing). Full release flow is documented in `INSTRUCTIONS.GIT.md`.
  - `scripts/create_mc_version.sh` — create new Minecraft version lines.

## Usage

Everything runs through the **`./tools.sh`** dispatcher — each command is a thin
wrapper around a script in `scripts/`, which you can still call directly:

```
./tools.sh setup              # turn the template into your project      (scripts/setup.sh)
./tools.sh setup_git          # bootstrap the repo + release branches    (scripts/setup_git.sh)
./tools.sh get_decomps        # fetch + decompile the MC/Fabric sources  (*_decompiled/setup.sh)
./tools.sh setup_publish      # set the Modrinth / CurseForge ids        (scripts/setup_publish.sh)
./tools.sh release            # promote staging to main and publish      (scripts/release.sh)
./tools.sh create_mc_version <ver> [base]    # start a new Minecraft version line       (scripts/create_mc_version.sh)
```

`./tools.sh setup` asks only for the mod name, a short description, the GitHub
`owner/repo`, and the Minecraft/Fabric/Cloth/Mod Menu versions (each pre-filled
with a default — press Enter to accept). The mod id, Java package
(`com.<author>.<modid>`), main class, and author are derived automatically; it
then rewrites every `__PLACEHOLDER__` token and renames the package/resource
paths. Piping input (or accepting every default with Enter) works non-interactively.

The scaffolding is split into single-purpose scripts under `scripts/`:

- **`scripts/setup.sh`** — generate the project (tokens + path renames).
- **`scripts/setup_git.sh`** — init the repo, commit, create the `<mc>-staging` /
  `<mc>-main` branches, push, and apply the branch-protection ruleset via the
  `gh` CLI.
- **`scripts/setup_publish.sh`** — write the Modrinth / CurseForge ids into
  `.github/workflows/publish.yml` and flip `.github/active` to `true` to turn the
  CI workflows on (run once those projects exist).
- **`scripts/release.sh`** / **`scripts/create_mc_version.sh`** — release driver + new
  Minecraft-version-line creator (kept for the project's whole life).
- **`scripts/lib.sh`** — the central library every script (and `tools.sh`)
  sources: colors, logging, `run`, prompts, `cd_repo_root`. All scripts are
  bash 3.2-safe (macOS stock bash).

`./tools.sh setup` offers to run `./tools.sh setup_git` when it finishes. Requirements:
`git`, `perl`, and (for the ruleset step) the `gh` CLI.

### Placeholders it fills

| Token                                                                | Meaning                                                                  |
| -------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `__MOD_ID__`                                                         | mod id (lowercase-hyphens); resource dirs, mixin json names, config name |
| `__MOD_NAME__`                                                       | display name                                                             |
| `__MOD_DESCRIPTION__`                                                | short description                                                        |
| `__PACKAGE__`                                                        | maven group == Java package (also the `src/**/java/<path>` dirs)         |
| `__MAIN_CLASS__`                                                     | main class name (`X` + `XClient`)                                        |
| `__AUTHOR__` / `__GITHUB_OWNER__` / `__GITHUB_REPO__`                | authorship + repo links                                                  |
| `__MC_VERSION__`                                                     | Minecraft version                                                        |
| `__LOADER_VERSION__` / `__LOOM_VERSION__` / `__FABRIC_API_VERSION__` | Fabric toolchain                                                         |
| `__CLOTH_CONFIG_VERSION__` / `__MODMENU_VERSION__`                   | config UI deps                                                           |
| `__MODRINTH_ID__` / `__CURSEFORGE_ID__`                              | publish targets                                                          |

Once you've run them, `scripts/setup.sh`, `scripts/setup_git.sh`, `scripts/setup_publish.sh`,
and this `README.md` are template-only — delete them (keep `tools.sh`,
`scripts/lib.sh`, `scripts/release.sh`, and `scripts/create_mc_version.sh`; you'll still use
`./tools.sh release`, `./tools.sh create_mc_version`, and `./tools.sh get_decomps`). Then
`./gradlew build`, add an icon at `src/main/resources/assets/<mod-id>/icon.png`,
optionally fetch the decompiled sources (`./tools.sh get_decomps`), and release
with `./tools.sh release` (it prompts for your GitHub PAT the first time).
