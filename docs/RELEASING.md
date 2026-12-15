# Releasing

Since 2.0 a release goes straight to **Latest** (`vX.Y.Z`, no rc, owner
2026-12-15): built and checked on the bench locally, published only after the
owner's yes. `.github/workflows/release.yml`'s header is the reference.

## Steps

1. **Version.** In `src/Version.h` set `MEGAOPEN_VERSION` to `X.Y.Z` and
   `MEGAOPEN_VERSION_WIRE` to `"MegaOpen X.Y.Z"` space-padded to 16 bytes.
   Add a `## [X.Y.Z]` section to `CHANGELOG.md` (the release notes come from
   it). Commit on the release branch.
2. **Checks** as CI runs them: `pio test -e native`, `pio run` for every env
   in `ci.yml`, `python tools/check_rules.py`,
   `gradle -p android testDebugUnitTest lintRelease assembleRelease`.
3. **Build the assets** from the clean, committed tree with `RELEASE_TAG=vX.Y.Z`
   (the local release script, e.g. `D:/mo-build/fix201/rel201.sh`):
   `megaopen-t2can-X.Y.Z.bin` (the main image), `megaopen-recovery-X.Y.Z.bin`,
   the `-factory-*` parts and `.json` (the first USB flash, NVS kept), the
   signed `megaopen-companion-X.Y.Z.apk` (built with `-PmegaopenAssets=…`;
   check it carries `assets/carview/megane_cc.glb` and `owner.json`) and
   `SHA256SUMS`. No `-dirty` stamp; keep the ELFs (`dist-X.Y.Z/elf`).
4. **Bench:** update a board the user's way, from the app over USB
   (Налаштування › Оновлення: the board goes to recovery, takes the image,
   starts it), and see the new `fw` in HELLO and a clean `[hb]`.
5. **The owner's yes**, then publish: push the tag by name
   (`git push origin vX.Y.Z`) and create the release with those files as
   Latest. The workflow run on that tag only checks the release exists and
   carries `SHA256SUMS`.

## AffaDisplay first

The library is pinned by tag in `platformio.ini` (`#vA.B.C`). A library
change is released there first (its own tag), then MegaOpen bumps the pin in
a commit of its own, then the steps above.

## Rules

* Push tags one by one by name. Never `git push --tags`: old local tags
  live under `refs/archive/tags/`, and a bulk push would publish them.
* Commits and tags use the repo-local identity (`www.andruxa@gmail.com`);
  check `git log -1 --format='%ae %ce'` before pushing.
* A release image never carries a `-dirty` stamp: build from a clean tree.
* Never force-push `master`, never move a published tag.
