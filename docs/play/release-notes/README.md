# Release notes for closed testing

A tag `v*` uploads its commit to Google Play's closed testing track (`alpha`). Its release notes
are `<lang>/<tag>.txt` in this folder, for `en-US` and `de-DE` (and any other language folder
added here), plain text, at most 500 characters each. Without them the CI run fails before
building. Example for `v0.2.0`: `en-US/v0.2.0.txt`, `de-DE/v0.2.0.txt`.

Builds of `main` (internal testing) get generated notes from the commit subjects instead.
See [docs/play-release.md](../../play-release.md), "Release flow".
