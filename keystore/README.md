# keystore/

`debug.keystore` is **public** (passwords `android`, alias `androiddebugkey`, certificate
SHA-256 `5d548db9…9e7c`, `CN=Android Debug`). It signs local builds only: `assembleDebug`, and
`assembleDev` / `assembleRelease` when no private key is configured, so APKs built on any machine
install over each other.

It is **not** used for anything published:

- Google Play: the private upload key (`docs/play-release.md`).
- Raumlicht Dev on Forgejo: the private Raumlicht Dev key since 2026-12-29 (README "Signing").
  Dev APKs published before then were signed with this key, which is therefore retired: as
  it is public, anyone could sign an "update" for them.

Never use it to sign an APK you hand out.
