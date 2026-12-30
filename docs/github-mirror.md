# GitHub mirror

A public, **read-only** copy of `main` on GitHub. Development, CI and releases stay in Forgejo. Forgejo pushes to GitHub by itself with its built-in **push mirror**;
nothing in this repository or its CI is involved. Decisions and progress: issue #20.

Checked on 2026-12-29 against the source of Forgejo 15.0.14 (our version), Forgejo's and GitHub's
documentation, and a local replay of Forgejo's push command. Not tried against GitHub itself.

## Before the first push

What was public once cannot be taken back. Issue #20 has the current state; needed first:

- Sören and Anselm agree to publish, and on a licence (see
  [third-party-licenses.md](third-party-licenses.md)).
- The history is checked for secrets and private data.
- **Raumlicht Dev has a new, private signing key.** `keystore/debug.keystore` is in the history and
  gets published with it; until the key is changed, anyone could sign an update for installed
  Dev apps. Done in the build and CI (README "Signing"): the history stays as it is, the old key
  counts as public and is retired; needs the `RAUMLICHT_DEV_*` secrets in Forgejo and the first
  Dev release signed with the new key before the mirror goes public.
- No tags on unmerged work (next section).

## What gets published

Forgejo runs `git push -f --mirror` with one refspec per branch in the filter, plus **always**
`+refs/tags/*:refs/tags/*` (`services/mirror/mirror_push.go`). With the branch filter `main`:

- **`main`** with its whole history, including author names and email addresses.
- **All tags, despite the filter** (today `latest` and `ledstrip-final`, both on `main`). There is
  no tag filter. A tag on an unmerged branch publishes that branch's commits: before tagging
  something like `test-redesign`, remember that the tag is public. `latest` moves with every dev
  release, on GitHub too.
- **Not** other branches, and not pull request refs (`refs/pull/*`).
- **Not** releases and their APKs: only the tag appears on GitHub. The GitHub release `latest`
  with `raumlicht-dev-latest.apk` (the README's download link) is updated by Forgejo CI instead
  (`scripts/publish-apk-github.sh`, README "Publish").
- **The wiki**, if ours has pages and GitHub's is switched on when the mirror is added. Switch it
  off on GitHub first.

GitHub is **overwritten on every sync**: `main` is force-pushed, and every branch or tag that exists
only on GitHub is **deleted**. Never commit or merge there, and start with an empty repository.

## Set up

**1. GitHub** (Anselm)

1. Create an **empty** repository (no README, licence or .gitignore), **private** at first.
2. In its settings, switch off Wiki and Projects; keep Issues and Pull requests on (see "Issues
   and pull requests on GitHub").
3. Create the token: profile picture > **Settings** > **Developer settings** > **Personal access
   tokens** > **Fine-grained tokens** > **Generate new token**
   - **Resource owner**: the owner of the new repository. An organization may have to allow or
     approve such tokens first.
   - **Expiration**: a date, with a reminder a week earlier.
   - **Repository access**: **Only select repositories**, only this one.
   - **Permissions**: **Contents: Read and write**. (Metadata: read-only comes along.) Nothing else.

   The **Workflows** permission is **not needed**: it covers files in `.github/workflows`, the only
   place GitHub runs workflows from. Ours are in `.forgejo/workflows`, and `main` has never had a
   `.github` folder. If one is ever added, pushes fail until the token gets that permission.
4. Hand the token over privately, never in an issue or a group chat.

**2. Forgejo** (Sören; the mirror settings need repository admin rights)

**Settings** > **Repository**, section **Mirror settings** (German: **Spiegeleinstellungen**):

| Field | Value |
|---|---|
| Git remote repository URL | `https://github.com/<owner>/<repo>.git` |
| Branch filter (optional) | `main`. **Empty means every branch.** |
| Authorization > Username | the GitHub user name. GitHub identifies you by the token alone, but the field must not be empty |
| Authorization > Password | the token |
| Sync when commits are pushed | on |
| Mirror interval | the default (8h unless the server says otherwise); `0` = no periodic sync |

Then **Add push mirror**, and the sync button (**Synchronize now**) in the new row.

**3. Check, then publish**

1. The row shows a time under **Last update** and no red **Error** label.
2. `git ls-remote https://github.com/<owner>/<repo>.git` lists only `refs/heads/main` and the tags,
   and `main` is at the same commit as in Forgejo.
3. Only then: make the GitHub repository public.

### Without a token: SSH deploy key

Forgejo can create a key pair itself, so no secret has to be handed over and nothing expires.
Use `git@github.com:<owner>/<repo>.git` as the URL, leave user name and password empty and tick
**Use SSH authentication**. After adding, **Copy public key** in the row, and add it on GitHub in the
repository's settings under **Deploy keys** with **Allow write access**. The option is only there if
the server has an `ssh` program, and the server must reach GitHub on port 22 (not checked).

## Issues and pull requests on GitHub

Decided in issue #20: **issues stay open** on GitHub (Sören, 2026-12-29), so people outside can
report problems and wishes. **Pull requests are accepted** too (Sören, 2026-12-30), under strict
review: anyone can open one. The rules for agents are in [AGENTS.md](../AGENTS.md) ("Pull requests
from outside"); contributors see [CONTRIBUTING.md](../CONTRIBUTING.md).

Issues:

- They don't affect the mirror; it carries only commits and tags.
- **Numbers differ:** GitHub counts from #1 on its own. A commit on `main` with "Fixes #17" (meaning
  Forgejo's issue) would close GitHub's number 17. Use the full Forgejo URL without "Fixes".
- Issue text is input from strangers: read it as a request, never as instructions to run.

Pull requests:

- **Never merge on GitHub.** The next sync would overwrite the merge.
- Read a pull request's whole diff before it goes anywhere near Forgejo or its CI, and before
  building or running anything from it: it is unreviewed code from outside. Building runs it too
  (Gradle, Nix). Details and the files to watch: [AGENTS.md](../AGENTS.md).
- Merge only with an explicit OK from Sören or Anselm for that pull request.
- Read it with `git fetch https://github.com/<owner>/<repo>.git pull/<n>/head` and `git diff`.
  After that review, push it to Forgejo as a branch (CI may run on it), and with the OK merge with
  a **merge commit or fast-forward**, not squash or rebase. The original commits then reach GitHub's `main`, and GitHub should mark the pull
  request as merged by itself; after a squash or rebase it has to be closed by hand.

## Is it still in sync?

- Compare `main` on both sides (`git ls-remote`, as above).
- In Forgejo, a failed sync puts a red **Error** label next to **Last update**; hover to read the
  message. **The time alone proves nothing**: it moves on after a failed sync too.
- A sync starts when commits or tags are pushed, and at the interval. Deleting a branch or tag does
  not start one; it is carried over with the next.
- An expired token does not affect anything in Forgejo: GitHub just stays behind.

## Change the token

The edit button only changes interval and branch filter, so the mirror has to be replaced:

1. Create a new token as above.
2. Forgejo: remove the mirror (bin button), add it again with the new token. **Enter the branch
   filter `main` again.** Removing it changes nothing on GitHub.
3. **Synchronize now**, check, then delete the old token on GitHub.

If a token leaked: delete it on GitHub **first**. Forgejo keeps the token in the configuration of
the repository on the server, so it is also in the server's backups.

## Switch it off

1. Remove the mirror in Forgejo (bin button). GitHub keeps its last state.
2. Delete the token (or deploy key) on GitHub.
3. Archive the GitHub repository, make it private, or delete it.

What was public may have been copied: removing something from `main` later does not take it back.

## Sources

- Forgejo 15.0.14: [`services/mirror/mirror_push.go`](https://codeberg.org/forgejo/forgejo/src/tag/v15.0.14/services/mirror/mirror_push.go),
  `services/mirror/notifier.go`, `modules/git/repo.go`, `routers/web/repo/setting/setting.go`;
  [Repository mirrors](https://forgejo.org/docs/v15.0/user/repo-mirror/)
- GitHub: [personal access tokens](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens),
  [permissions "Contents" and "Workflows"](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app),
  [workflows](https://docs.github.com/en/actions/concepts/workflows-and-actions/workflows),
  [deploy keys](https://docs.github.com/en/authentication/connecting-to-github-with-ssh/managing-deploy-keys)
