# One Run Branch per Run Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every Nextflow run gets its own lakeFS run branch, so concurrent runs that share a session id never merge or delete each other's branch; a failed run merges its work directory and discards its output directory.

**Architecture:** `NextflowLakeFSFileSystem` names the run branch `nf-<session>-<ref>-<runId>` and always creates it fresh; it gains `discardRunBranch()` in place of `discardRunBranchIfEmpty()`. `LakeFSObserver` makes one run id per run, and on failure commits+merges branches that hold only the work directory (message suffixed ` (failed run)`) and discards branches that hold the output directory.

**Tech Stack:** Groovy (`@CompileStatic`), Nextflow plugin API, lakeFS Java SDK, Spock, Gradle.

**Spec:** `docs/superpowers/specs/2026-12-16-unique-run-branch-design.md`

## Global Constraints

- Work in `/home/coder/nf-lakefs` on a new branch `fix/58-unique-run-branch` off `master`.
- Run branch name: `nf-<session id>-<branch>-<run id>`, run id = 8 lowercase hex characters, random per run.
- A run branch is never looked up or reused; a 409 on create is an error.
- Failed-run commit/merge message: `<message> (failed run)`.
- A branch that holds the output directory (whether or not `autoCommit` is on, when the output dir is on that branch) is discarded on failure, never merged.
- On merge failure (success or failure path) keep today's behaviour: run branch kept + visible `<run branch>-failed` copy.
- Release version: `0.8.1`.
- Unit tests: `./gradlew test --tests '<Spec>'`; full: `make test`. Live specs run only when `LAKEFS_*` env vars are set (see `build.gradle` `test {}`).

## Review Focus

1. Two runs with the same session id on the same branch, one finishing while the other still writes (the `wf-2eb8738d93` incident) — the second run must keep writing and merge its own work. Pinned by Task 1 (distinct names) and Task 3 (live).
2. A failed run whose work-dir merge is refused (conflict with another run) — `onFlowComplete` must not throw; branch kept with a `-failed` copy. Pinned in Task 2.
3. A failed run whose output and work dir are on the same branch — discarded, nothing merged into the output branch. Pinned in Task 2.
4. A failed run that wrote nothing to its work dir — commit says "no changes", merge says "no changes", branch deleted, no error. Pinned in Task 2.
5. A discard whose delete call fails — warn, keep going, no exception. Pinned in Task 1.

---

### Task 1: Unique run branch name and unconditional discard in the file system

**Files:**
- Modify: `src/main/groovy/nextflow/lakefs/NextflowLakeFSFileSystem.groovy` (run-branch section, lines ~40–155)
- Test: `src/test/groovy/nextflow/lakefs/LakeFSRunBranchSpec.groovy`

**Interfaces:**
- Produces:
  - `static String runBranchName(String sessionId, String ref, String runId)` → `"nf-${sessionId}-${ref}-${runId}"` (replaces the 2-arg form).
  - `static String newRunId()` → 8 lowercase hex chars (e.g. from `UUID.randomUUID()` or `SecureRandom`).
  - `synchronized void beginRunBranch(String sessionId, String runId)` — no `branchExists` call; `createHiddenBranch(repository, name, ref)`; any `ApiException` propagates; second call on the same FS is a no-op (as today).
  - `synchronized boolean discardRunBranch()` — replaces `discardRunBranchIfEmpty()`: no run branch → `false`; else `deleteBranch`, log info `Deleted the run branch '<name>' of repository '<repo>': the run failed`, set `runBranch = null`, return `true`; on any exception log warn `Could not delete the run branch '<name>' of repository '<repo>': <msg>` and return `false`.
  - `commitRunBranch(String)` unchanged.

- [ ] **Step 1: Create the branch**

```bash
cd /home/coder/nf-lakefs && git checkout master && git pull --ff-only && git checkout -b fix/58-unique-run-branch
```

- [ ] **Step 2: Update the failing tests in `LakeFSRunBranchSpec`**

Change `RUN` to `'nf-' + SESSION + '-work-0a1b2c3d'` with `RUN_ID = '0a1b2c3d'`; every `beginRunBranch(SESSION)` becomes `beginRunBranch(SESSION, RUN_ID)`; drop `branchExists('repo', RUN)` expectations from begin tests (add `0 * client.branchExists(*_)` to the create test).

- `'the run branch name is made of the session, the named branch and the run id'`: `runBranchName(SESSION, 'work', RUN_ID) == RUN`.
- `'a new run id is 8 hex characters and differs between runs'`: `newRunId() ==~ /[0-9a-f]{8}/` and `(1..20).collect { newRunId() }.toSet().size() == 20`.
- `'two runs of the same session on the same branch get different run branches'`: two FS on `work`, `beginRunBranch(SESSION, 'aaaaaaaa')` / `(SESSION, 'bbbbbbbb')` → `apiRef()`s differ; `1 * createHiddenBranch('repo', 'nf-…-work-aaaaaaaa', 'work')` and same for `bbbbbbbb`.
- Replace `'a run branch that exists (a resumed run) is used as it is'` with `'a run branch that already exists is an error, the lakeFS calls stay on the named branch'`: `createHiddenBranch` throws `ApiException(409, …)` → `thrown(ApiException)`, `!fs.hasRunBranch()`, `fs.apiRef() == 'work'`.
- Delete `'another run creating the same branch at the same moment is not an error'`.
- Replace the four `discardRunBranchIfEmpty` tests (`with nothing of its own`, `with uncommitted work is kept`, `with commits of its own`, `kept when it cannot be checked`) with:
  - `'a failed run discards its run branch without committing or merging'`: `discardRunBranch()` is `true`; `1 * deleteBranch('repo', RUN)`; `0 * commit(*_)`; `0 * merge(*_)`; `0 * hasUncommittedChanges(*_)`; `!fs.hasRunBranch()`.
  - `'a run branch that cannot be deleted is kept, without an error'`: `deleteBranch` throws `ApiException(500,'boom')` → result `false`, `noExceptionThrown()`, `fs.hasRunBranch()`.
- Keep `'without a run branch there is nothing to discard'`, calling `discardRunBranch()`.
- Remaining tests (finish, merge retries, visible branch, copies, equality) only change the begin call.

- [ ] **Step 3: Run to see them fail**

Run: `./gradlew test --tests 'nextflow.lakefs.LakeFSRunBranchSpec'`
Expected: compilation failure (no `runBranchName(String,String,String)`, `beginRunBranch(String,String)`, `newRunId`, `discardRunBranch`).

- [ ] **Step 4: Implement the Interfaces above in `NextflowLakeFSFileSystem`**

Update the section comment and `beginRunBranch` Javadoc: the branch is unique to the run and never reused (several runs may share a session id); remove the "a failed run keeps its branch" wording. `exposeRunBranch`'s comment "a resumed run finds it by name" becomes "kept for a person to inspect or merge".

Keep the build compiling (Spock compiles all test sources together): in `LakeFSObserver` call `beginRunBranch(sessionId, NextflowLakeFSFileSystem.newRunId())` and `discardRunBranch()` (Task 2 replaces both properly); in `LakeFSRunBranchLiveSpec` change only the `run()` helper to `beginRunBranch(session, NextflowLakeFSFileSystem.newRunId())`, `cleanupSpec()`'s name computation to compile, and `discardRunBranchIfEmpty()` → `discardRunBranch()` (its assertions are rewritten in Task 3).

- [ ] **Step 5: Run the spec**

Run: `./gradlew test --tests 'nextflow.lakefs.LakeFSRunBranchSpec'`
Expected: PASS. (`LakeFSObserverSpec` compiles but some of its tests fail until Task 2.)

- [ ] **Step 6: Commit**

```bash
git add src/main/groovy/nextflow/lakefs/NextflowLakeFSFileSystem.groovy src/main/groovy/nextflow/lakefs/LakeFSObserver.groovy src/test/groovy/nextflow/lakefs/LakeFSRunBranchSpec.groovy src/test/groovy/nextflow/lakefs/LakeFSRunBranchLiveSpec.groovy
git commit -m "fix: give every run its own run branch, never reuse one"
```

---

### Task 2: Observer — one run id per run, finish run branches on failure

**Files:**
- Modify: `src/main/groovy/nextflow/lakefs/LakeFSObserver.groovy`
- Test: `src/test/groovy/nextflow/lakefs/LakeFSObserverSpec.groovy`

**Interfaces:**
- Consumes: `NextflowLakeFSFileSystem.newRunId()`, `beginRunBranch(String, String)`, `discardRunBranch()`, `LakeFSCommitSupport.commit(Path, String)` (Task 1).
- Produces:
  - `String runId = NextflowLakeFSFileSystem.newRunId()` — package-visible field on `LakeFSObserver`, set once per observer; tests assign it.
  - `static final String FAILED_RUN_SUFFIX = ' (failed run)'`.
  - Private `boolean holdsOutput(NextflowLakeFSPath dir)`: `session.getOutputDir()` is a `NextflowLakeFSPath` with the same file system as `dir`.

- [ ] **Step 1: Update the failing tests in `LakeFSObserverSpec`**

In every test that begins run branches set `observer.runId = 'r1r2r3r4'` before `onFlowCreate` (construct the observer into a variable where tests use `new LakeFSObserver(...).onFlowCreate(session)`), and suffix every expected run branch name with `-r1r2r3r4`; drop `branchExists` stubs/expectations that only served `beginRunBranch`.

New/replaced tests:
- Replace `'a failed run keeps its run branches, nothing is committed or merged'` with `'a failed run merges its work dir and discards its output dir'`: outputDir `repo/out`, bucketDir `repo/work`, `isSuccess() >> false`, `LakeFSObserver(true, true)` → `1 * commit('repo', 'nf-S-work-r1r2r3r4', 'hello (failed run)') >> 'c'`, `1 * merge('repo', 'nf-S-work-r1r2r3r4', 'work', 'hello (failed run)') >> 'm'`, `1 * deleteBranch('repo', 'nf-S-work-r1r2r3r4')`, `1 * deleteBranch('repo', 'nf-S-out-r1r2r3r4')`, `0 * commit('repo', 'nf-S-out-r1r2r3r4', _)`, `0 * merge('repo', _, 'out', _)`.
- `'a failed run whose output and work dir share a branch discards it'`: both on `repo/main`, `isSuccess() >> false` → `1 * deleteBranch('repo', 'nf-S-main-r1r2r3r4')`, `0 * commit(*_)`, `0 * merge(*_)`.
- `'a failed run with only the work dir committed still discards a branch the output dir is on'`: `LakeFSObserver(false, true)`, both on `repo/main`, failed → same assertions as above.
- `'a failed run whose work dir cannot be merged keeps it visible and does not throw'`: failed, work only (`LakeFSObserver(false, true)`, bucketDir `repo/work`, outputDir `/tmp/out` as a local `Paths.get`); set the FS `mergeRetryDelayMillis = 1` via `fileSystemFor(provider,'repo','work')`; `merge` always throws `ApiException(409,'conflict')` → `1 * createBranch('repo', 'nf-S-work-r1r2r3r4-failed', 'nf-S-work-r1r2r3r4')`, `0 * deleteBranch('repo', 'nf-S-work-r1r2r3r4')`, `noExceptionThrown()`.
- `'a failed run that wrote nothing to its work dir deletes the run branch quietly'`: failed, work only; `commit` throws `ApiException(400,'Bad Request',[:],'{"message":"commit: no changes"}')`, `merge` throws the same → `1 * deleteBranch('repo', 'nf-S-work-r1r2r3r4')`, `noExceptionThrown()`.
- Replace `'a failed run that wrote nothing deletes its run branches'` (covered by the above).
- `'every run branch of one run carries the same run id'`: after `onFlowCreate` with output `repo/out` and bucket `repo/work`, both `apiRef()`s end with `'-' + observer.runId`.
- `'onFlowComplete should skip when the workflow did not succeed'` — keep, and add `0 * client.commit(*_)` / `0 * client.deleteBranch(*_)` if the test has no run branches (no session id or non-lakeFS dirs).

- [ ] **Step 2: Run to see them fail**

Run: `./gradlew test --tests 'nextflow.lakefs.LakeFSObserverSpec' --tests 'nextflow.lakefs.LakeFSRunBranchSpec'`
Expected: FAIL (no `runId` field; failure path still calls `discardRunBranchIfEmpty`).

- [ ] **Step 3: Implement in `LakeFSObserver`**

- `beginRunBranches()`: `fileSystem.beginRunBranch(sessionId, runId)`; info log unchanged. Update its Javadoc (unique per run).
- `onFlowComplete()` failure branch: for each `dir` in `committedDirs()` with a run branch (`fileSystem.hasRunBranch()`): if `holdsOutput(dir)` → `discardRunBranch()`; else → `LakeFSCommitSupport.commit(dir, commitMessage() + FAILED_RUN_SUFFIX)`, wrapped in the same `ApiException`/`Exception` catch-and-log as the success loop (extract that loop body into a private `void finish(NextflowLakeFSPath dir, String message)` used by both paths). Directories without a run branch (no session id) are left alone on failure, as today.
- Update the class/method comments that say failed runs keep their branches for resume.

- [ ] **Step 4: Run the specs**

Run: `./gradlew test --tests 'nextflow.lakefs.LakeFSObserverSpec' --tests 'nextflow.lakefs.LakeFSRunBranchSpec' --tests 'nextflow.lakefs.LakeFSCommitSupportSpec' --tests 'nextflow.lakefs.LakeFSExtensionSpec'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/groovy/nextflow/lakefs/LakeFSObserver.groovy src/test/groovy/nextflow/lakefs/LakeFSObserverSpec.groovy
git commit -m "fix: merge the work dir and discard the output dir of a failed run"
```

---

### Task 3: Live regression, README, release 0.8.1

**Files:**
- Modify: `src/test/groovy/nextflow/lakefs/LakeFSRunBranchLiveSpec.groovy`
- Modify: `README.md` ("Run branches: several runs on one branch", lines ~214–228; the `lakefsCommit` paragraph ~242)
- Modify: `build.gradle:6`, `validation/nextflow.config:2`

**Interfaces:**
- Consumes: Task 1's `runBranchName(String,String,String)`, `newRunId()`, `beginRunBranch(String,String)`, `discardRunBranch()`.

- [ ] **Step 1: Update the live spec**

- `run(provider, session)` → `run(provider, session, String runId = NextflowLakeFSFileSystem.newRunId())`, calling `beginRunBranch(session, runId)`; tests read the branch name from `fs.apiRef()`.
- `cleanupSpec()`: delete `base`, then every branch from `branchesApi.listBranches(REPO).prefix('nf-').showHidden(true).amount(1000)` whose id starts with any `'nf-' + session + '-' + base + '-'` (force delete, ignore errors). Check the SDK's list-branches request has `showHidden`; if not, record created names in a `@Shared List<String> created` and delete those plus `+ '-failed'`.
- Existing two-runs test: assert `!branchExists(runA.apiRef-at-start)` using names captured before commit.
- Replace `'a run that did not finish keeps its work, and the same session finds it again'` with `'two runs of the same session: one finishing does not take the branch from the other'`: `runA = run(provider, sessions[2])`, `runB = run(provider, sessions[2])`; both write a file; `runA.commitRunBranch('a')`; then `runB` writes a second file (must not throw), `Files.exists` of its first file through `runB`, then `runB.commitRunBranch('b')`; all three files on `base`; neither run branch exists.
- Replace `'a failed run that wrote nothing leaves no run branch; one with work or commits keeps it'` with `'a discarded run branch is gone and its work never reaches the named branch'`: write a file, `discardRunBranch()` is `true`, branch gone, `!onBranch(base, file)`.
- Shrink `sessions` to the number still used.

- [ ] **Step 2: Run the live spec (if credentials are available)**

Run: `./gradlew test --tests 'nextflow.lakefs.LakeFSRunBranchLiveSpec'` with `LAKEFS_ACCESS_KEY`, `LAKEFS_SECRET_KEY`, `LAKEFS_API_URL`, `LAKEFS_TEST_REPO`, `LAKEFS_TEST_BRANCH` set (or the `lakefs.*` Gradle properties mapped in `build.gradle`).
Expected: PASS; without credentials it is skipped — say so in the report, do not claim it passed.

- [ ] **Step 3: Rewrite the README "Run branches" section**

Points to cover, in the README's existing voice: branch `nf-<session id>-<branch>-<run id>` created per run, never reused, so runs sharing a session id (`-resume <id>` for a shared cache) do not interfere; success → commit, merge, delete; failure → a branch with only the work directory is committed and merged (message `<message> (failed run)`) so a resumed run finds the finished tasks there, a branch holding the output directory is deleted unmerged (a resumed run publishes again); merge refused → branch kept, visible `-failed` copy, for a person to inspect/merge; a run killed before it ends leaves its hidden branch behind (list with `show_hidden=true`, delete by hand). Remove step 4's "continues on it" and the `discard if empty` wording.

- [ ] **Step 4: Bump to 0.8.1**

`build.gradle:6` → `version = '0.8.1'`; `validation/nextflow.config:2` → `id 'nf-lakefs@0.8.1'`.

- [ ] **Step 5: Full test run**

Run: `make test`
Expected: BUILD SUCCESSFUL; report the live specs as skipped if no credentials.

- [ ] **Step 6: Commit**

```bash
git add src/test/groovy/nextflow/lakefs/LakeFSRunBranchLiveSpec.groovy README.md build.gradle validation/nextflow.config docs/superpowers CLAUDE.md
git commit -m "docs: run branches are per run; release 0.8.1"
```

The PR from `fix/58-unique-run-branch` must say `Fixes #58` (https://github.com/Cytoreason/nf-lakefs/issues/58). Releasing/publishing 0.8.1 and updating the nf-cytocc validation configs and the e2-nextflow `nf-lakefs@0.8.0` pin are follow-ups for the user, not part of this plan.
