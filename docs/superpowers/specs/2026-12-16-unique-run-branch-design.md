# One run branch per run, finished on failure too

Status: design, approved (2026-12-16). Issue: Cytoreason/nf-lakefs#58. Target release: nf-lakefs 0.8.1.

## Why

The run branch exists only to isolate one run's writes until they are merged. Its name,
`nf-<session id>-<branch>`, assumes one run per session at a time. e2-nextflow deliberately runs many pipelines
with one fixed `-resume` session id (global caching through cyto-cc's server-side cache), so concurrent runs
share one run branch and the first one to finish merges and deletes it under the others.

Seen in cyto-cc workflow `wf-2eb8738d93` (2026-12-16): it started at 08:38, found
`nf-bd7d57bb-…-work` on `test-mt-e2e-test` ("a resumed run": it was another live run's branch), the other run
(output `notebook_test_e2e`) merged and deleted it at 08:39:29 (merge `03553f42` on `work`), and from 08:43 every
lakeFS call of `wf-2eb8738d93` got `404 branch not found` until the run failed.

Keeping a failed run's branch so that a resumed run can continue on it is what forces the shared name. It buys
little: with cyto-cc the cache is server-side, and the finished tasks of a failed run reach the work branch anyway
if the failed run merges its work directory.

## Goals

- Concurrent runs, whatever their session id, never share a run branch.
- No run branch is left behind by a run that reaches the end of the workflow (success or failure), except when a
  merge fails.
- A resumed run still finds the finished tasks of an earlier failed run in its work directory.

## Non-goals

- Cleaning up run branches of runs that never reached `onFlowComplete` (pod killed, JVM crash). They stay, hidden,
  as today; with unique names they accumulate and need occasional manual or scheduled cleanup.
- Changing anything in nf-cytocc beyond pinning the new version.

## Approaches

1. **Unique name; on failure merge the work directory, discard the output directory (chosen).** Every run is
   self-contained; a failed run's work still feeds later resumes through the work branch; no half-published
   output on the output branch.
2. Unique name; on failure delete both without merging. Simpler, fine for cyto-cc, but a plain local
   `-resume` loses the finished tasks of the failed run.
3. Keep the shared name and add a lock so a second live run refuses it. Keeps resume-on-the-branch, but turns
   global caching into "one run at a time" per session and branch: works against why e2-nextflow shares the id.

## Design

- **Name.** `nf-<session id>-<branch>-<run id>`, `<run id>` 8 random hex characters made when the run branch
  begins. Always created fresh from the named branch; never looked up. A 409 on create (name collision) is an
  error, not "created in the meantime".
- **Success.** Unchanged: commit, merge into the named branch (with retries), delete the run branch, delete a
  stale visible `-failed` copy.
- **Failure, work directory** (`autoCommitWorkDir`, the branch of `bucketDir`/`workDir`): the same as success:
  commit, merge, delete. Message: the commit message, marked as from a failed run
  (e.g. `<message> (failed run)`). Partial task directories on the work branch are harmless: Nextflow does not
  treat them as cached and reruns the task in a new directory.
- **Failure, output directory** (`autoCommit`): delete the run branch without committing or merging. A resumed
  run publishes the outputs again from its cached tasks.
- **Branch that is both** (output and work directory on the same repository and branch): treated as an output
  branch on failure (discarded). Builder's call: publishing half outputs is the worse outcome.
- **Merge fails** (conflict, or retries exhausted), on success or failure: as today, the run branch is kept and a
  visible copy `<run branch>-failed` is created and named in the error/log. A later run no longer resumes on it;
  it is there for a person to inspect or merge.
- **README.** The "Run branches" section is rewritten: unique name, what happens on success and on failure, that a
  resumed run does not continue on an old run branch, leftover branches of killed runs.

## Left to the builder

- Where the work/output distinction is carried (e.g. the observer passes a flag per branch to the file system,
  or the file system is told its role when the run branch begins).
- The exact failed-run commit message suffix and log wording.
- Test layout: unit specs in `LakeFSRunBranchSpec` / `LakeFSObserverSpec`, and `LakeFSRunBranchLiveSpec` for
  two concurrent runs of one session against a real lakeFS.
