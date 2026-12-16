# nf-lakefs

Nextflow plugin for `lakefs://` paths. Build/test: `make assemble`, `make test` (`./gradlew test`). Live specs
(`*LiveSpec`, `LakeFSNioSpec`, …) run only when the `LAKEFS_*` env vars mapped in `build.gradle` `test {}` are set;
otherwise they are skipped — never report a skipped live spec as passed.

## How a change goes in: issue → branch → PR → merge → publish → release

Every change, fix or feature, follows these steps in order.

1. **Issue.** Open a GitHub issue on `Cytoreason/nf-lakefs` (search open and closed issues first; link related
   ones). Type `Bug` for a defect, `Feature` for new behaviour, `Task` for chores. The body says what is wrong or
   wanted, where it was seen (workflow id, log lines), and the planned fix.
2. **Branch.** From an up-to-date `master`: `fix/<issue>-<short-slug>` for a bug, `feat/<issue>-<short-slug>` for a
   feature (e.g. `fix/58-unique-run-branch`). Commits use conventional prefixes (`fix:`, `feat:`, `docs:`,
   `test:`, `chore:`).
3. **Version.** Decide from the issue type, on the branch, before the PR:
   - Bug → **patch** (`0.8.0` → `0.8.1`), also when fixing it changes behaviour users can see (say so in the PR).
   - Feature → **minor** (`0.8.1` → `0.9.0`).
   When it is not clear which one an issue is, ask the user.
   Bump it in **both** `build.gradle` (`version = '…'`) and `validation/nextflow.config` (`id 'nf-lakefs@…'`), and
   describe user-visible behaviour changes in `README.md` in the same PR. Check the latest tag
   (`git ls-remote --tags origin`) so two open PRs don't claim the same version.
4. **PR.** Into `master`. Title: the issue title in conventional form; body: summary, test evidence (what ran,
   what was skipped), the version and why patch/minor, and `Fixes #<issue>` so merging closes the issue.
   `make test` passes before the PR is opened.
5. **Merge.** The user merges, never Claude. Wait for it.
6. **Publish.** After the merge, from the merged `master` (`git checkout master && git pull --ff-only`, confirm
   `build.gradle` has the new version): `make release` (`./gradlew releasePlugin`) publishes the plugin to the
   Nextflow plugin registry. It needs the user's registry token; if it fails on authentication, stop and ask —
   do not look for or create credentials. Publishing is outward-facing: confirm with the user before running it.
7. **Release + tag.** Create a GitHub release whose tag is the bare version (`0.8.1`, no `v`) on the merge commit
   on `master`, title `<version>` or `<version> - <short summary>`, notes generated from the merged PRs
   ("What's Changed" + "Full Changelog: <previous>...<version>"). Confirm with the user before creating it.

After a release, pipelines that pin the plugin (`nf-lakefs@<version>`, e.g. nf-cytocc's validation configs and
e2-nextflow's launch command) need their pin updated separately — mention it, don't change other repos unasked.
