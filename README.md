# Nextflow lakeFS Plugin (`nf-lakefs`)

This plugin integrates Nextflow with lakeFS, allowing you to use `lakefs://` URIs as inputs and outputs in your pipelines. It brings the power of data versioning, reproducibility, and atomic operations to your Nextflow workflows.

The plugin treats lakeFS repositories and branches as a native file system, enabling seamless data management without requiring manual pre-loading or post-processing steps.

## Plugin availability

The nf-lakefs plugin is published and distributed via the official Nextflow plugin registry.

➡️ Registry page:
https://registry.nextflow.io/plugins/nf-lakefs

## Features

*   **Native URI Support:** Use `lakefs://<repo>/<branch>/<path>` URIs directly in your Nextflow scripts and `nextflow.config`.
*   **Read Inputs:** Stage input files from a lakeFS repository for use in your processes.
*   **Publish Outputs:** Publish output files from your processes directly to a lakefs repository branch.
*   **Transparent Authentication:** Securely configure your lakeFS credentials.

## Installation

To use the plugin, add the following to your `nextflow.config` file. Replace `<version>` with the desired plugin version (e.g., `0.1.0`).
```groovy 
plugins {
    id 'nf-lakefs@<version>'
}
```

## Configuration

After installation, you must configure the plugin with your lakeFS server details and credentials. This is also done in your `nextflow.config`.
In addition there are 2 modes of the plugin to read and write data from/to lakefs. 
1. signed_url - The plugin requests a signed url for the file he wants to consume from lakefs, or generates a cloud provider storage signed url to use for the write request of a new file.
2. physical_path - The plugin requests the cloud provider specific physical path (s3:// or gs:// for example) and delegates the request to the relevant nextflow plugin to process the read or write request. by that nextflow process should have the permissions to use the cloud provider specific api requests.
   The plugin of the repository's backend (`nf-google` for `gs://`, `nf-amazon` for `s3://`) is started together with the lakeFS file system, so an offline installation must include it.
```groovy
lakefs {
    apiUrl    = 'https://your-lakefs-server.example.com/api/v1'
    accessKey = 'YOUR_LAKEFS_ACCESS_KEY'
    secretKey = 'YOUR_LAKEFS_SECRET_KEY'
    transferMode = 'signed_url'
    autoCreateBranch = false
    autoCreateBranchSource = 'main'
}
```

### Configuration Options

| Option | Required | Default | Description |
|--------|----------|---------|-------------|
| `apiUrl` | Yes | - | lakeFS API endpoint URL (must end with `/api/v1`) |
| `accessKey` | Yes | - | lakeFS access key |
| `secretKey` | Yes | - | lakeFS secret key |
| `transferMode` | No | `signed_url` | Transfer mode: `signed_url` or `physical_path` |
| `autoCreateBranch` | No | `false` | Automatically create branch if it doesn't exist when writing |
| `autoCreateBranchSource` | No | `main` | Source branch to create new branches from |
| `readTimeout` | No | `60s` | HTTP read timeout for lakeFS API calls |
| `connectTimeout` | No | `30s` | HTTP connect timeout for lakeFS API calls |
| `allowedSchemaBucketsForLinking` | No | `[]` | **Deprecated**: use the lakeFS permission `fs:ImportFromStorage` and set this to `['*']` (see below). Whitelist of cloud storage scheme+bucket entries (e.g. `s3://bucket`, `gs://bucket`; bucket name patterns such as `gs://*-public-*` or `*` for any are accepted, see below) allowed as link sources when the source bucket differs from the repository's backing bucket. Linking does not depend on `transferMode`, which only decides how data is copied. |
| `autoCommit` | No | `false` | Automatically commit the branch backing the workflow output directory once the workflow completes successfully; the run works on a private branch that is merged at the end. See [Committing Changes](#committing-changes). |
| `autoCommitWorkDir` | No | `true` | The same for the branch backing the work directory (`bucketDir` / `workDir`), when it is a `lakefs://` path. |
### Auto-Create Branch

When `autoCreateBranch` is enabled, the plugin will automatically create a new branch if it doesn't exist when you attempt to write to it. This is useful for workflows that dynamically create output branches.

```groovy
lakefs {
    apiUrl    = 'https://your-lakefs-server.example.com/api/v1'
    accessKey = 'YOUR_LAKEFS_ACCESS_KEY'
    secretKey = 'YOUR_LAKEFS_SECRET_KEY'
    autoCreateBranch = true
    autoCreateBranchSource = 'main'  // New branches will be created from 'main'
}
```

With this configuration, writing to `lakefs://my-repo/new-branch/file.txt` will automatically create `new-branch` from `main` if it doesn't already exist.

### allowedSchemaBucketsForLinking (deprecated)

> **Deprecated since 0.9.0.** Restrict where a repository may link from with the lakeFS permission `fs:ImportFromStorage` (see "lakeFS decides" below) and set `allowedSchemaBucketsForLinking = ['*']`. A configured list that names buckets still works and logs a deprecation warning.

When using `java.nio.file.Files.createLink()` or publishing with the `lakefs.transfer: link` tag, the plugin may need to determine whether two paths refer to the same underlying cloud storage backend .

The `allowedSchemaBucketsForLinking` option allows you to explicitly whitelist cloud storage **scheme + bucket** combinations that are allowed to be treated as equivalent backends for linking as source for a target repository which has a namespace defined with different backed storage.

As an example you might have a repo lakefs://repo1 which has a namespace defined for gs://bucket-back so you can link files to this repo from ; 'gs://bucket1' and 'gs://bucket2' by setting :  
```groovy
lakefs {
    allowedSchemaBucketsForLinking = [
            'gs://bucket1',
            'gs://bucket2'
    ]
}
```

The same applies to S3-backed repos:
```groovy
lakefs {
    allowedSchemaBucketsForLinking = [
            's3://bucket1',
            's3://bucket2'
    ]
}
```

#### Patterns

An entry can also be a pattern for the bucket name, with `*` for any characters and `?` for exactly one; everything else is literal:

| Entry | Allows linking from |
|---|---|
| `gs://bucket1` | exactly that bucket (as before) |
| `gs://*-public-*` | every GCS bucket whose name contains `-public-` |
| `s3://*` | every S3 bucket |
| `*` | every bucket of the repository's storage backend |

```groovy
lakefs {
    allowedSchemaBucketsForLinking = ['gs://bucket1', 'gs://*-public-*']
}
```

Notes:
- The scheme must still match the repository's storage backend, whatever the entry says: a `gs://` object is never linked into an S3-backed repository.
- Objects inside the repository's own storage namespace are never linked (lakeFS only accepts those with a signature it issued); they are copied.
- lakeFS does not read the object when it is linked, so a link to a bucket it has no access to only fails when someone reads it. A linked object also lives only as long as its source does. A bare `*` therefore leaves that decision to whoever sets it: with the lakeFS permission above, that is lakeFS.
- The list can also be assigned at runtime to the provider's `allowedSchemaBucketsForLinking` property; it accepts the same entries and is combined with the configured list.

#### Link or copy when publishing: use the `lakefs.transfer` tag (0.10.0)

**Recommended:** to choose between linking and copying, set the `lakefs.transfer` tag and leave `mode` unset. Do not rely on `mode` for this.

On `publishDir`:

```groovy
publishDir "lakefs://my-repo/main/out", tags: ['lakefs.transfer': 'copy']
```

On a workflow output:

```groovy
output {
    results {
        path 'results'
        tags(['lakefs.transfer': 'copy'])
    }
}
```

| `lakefs.transfer` | Result |
|---|---|
| `link` | the published file points at the source's data, stored once; copied where a link is not possible |
| `copy` | the data is copied, from `lakefs://`, `gs://` or `s3://` sources |
| not set | linked wherever possible; copied with `mode: 'copyNoFollow'` |

**Why not `mode`?** Because **Nextflow forces `copy` on a non-local path**. Symbolic and hard links only exist on a local file system, so for a `lakefs://` destination Nextflow turns an unset mode, `symlink`, `rellink` and `link` into `copy` before the plugin is called. The plugin cannot tell them apart from `mode: 'copy'`, and links wherever it can. So **`mode: 'copy'` does not guarantee a copy** on lakeFS, unlike on a local file system. `copyNoFollow` does copy, but its name is about symbolic links.

**Which value?**
- `copy` for results that must stay readable on their own: a linked file depends on the storage it points at, and breaks if that data is deleted or expires.
- `link` for large files whose source is kept at least as long as the published data: nothing is stored twice.

Linking works in both transfer modes: it only records the source's storage address and moves no data. `transferMode` matters when the data is copied.

Also note:
- Any other value stops the run when publishing starts, like a wrong publish `mode`, whatever `failOnError` says.
- `link` together with `mode: 'copyNoFollow'` fails the transfer.
- The tag applies to every file of a directory output, and is not stored in the object's metadata.
- Destinations other than `lakefs://` ignore the tag.
- A copy within one repository uses lakeFS's copy API, which does not save your other publish tags on the new object.

#### lakeFS decides: a refused link fails (0.9.0)

A link from outside the repository's storage needs `fs:ImportFromStorage` on `arn:lakefs:fs:::namespace/<address>` (and `fs:WriteObject` on the object). When lakeFS refuses it (HTTP 401 or 403) the transfer **fails** with a `LinkDeniedException` that carries lakeFS's reason, e.g. `not allowed to fs:ImportFromStorage`. Before 0.9.0 the refusal was logged at debug level and the data was copied, which put data from a bucket the policy had just refused into the repository anyway.

To let the lakeFS policy be the only gatekeeper, allow any bucket on the client and grant `ImportFromStorage` per bucket on the key:
```groovy
lakefs {
    allowedSchemaBucketsForLinking = ['*']
}
```
```json
{ "action": ["fs:ImportFromStorage"], "effect": "allow", "resource": "arn:lakefs:fs:::namespace/gs://my-bucket/*" }
```

Other refusals still fall back to a copy (for example 400 for an address inside the repository's own storage namespace, which lakeFS only accepts with a signature), and a source the whitelist does not allow never attempts a link. This is a breaking change for a key that lacks `fs:ImportFromStorage` on a bucket in the whitelist: it used to copy, now it fails.

When using `physical_path` with an S3-backed lakeFS repository, also configure your AWS credentials in `nextflow.config`:
```groovy
aws {
    accessKey = '<AWS_ACCESS_KEY_ID>'
    secretKey = '<AWS_SECRET_ACCESS_KEY>'
    region    = 'eu-central-1'
}
```

## Usage Example

Once configured, you can use `lakefs://` URIs just like you would with `s3://` or `gs://`.

Here is a simple pipeline that reads a file from a lakeFS repository, processes it, and publishes the result back to the same repository.

**`main.nf`**
```groovy
params.input = 'lakefs://my-repo/main/path/to/**/config.yaml'
params.output_dir = 'lakefs://my-repo/output/path/to/'

process EXAMPLE_PROCESS {
    // link or copy is chosen by the tag, not by `mode` (see "use the lakefs.transfer tag" above)
    publishDir params.output_dir, tags: ['lakefs.transfer': 'copy']

    input:
    path my_file

    output:
    path 'result.txt'

    script:
    """
    echo "Processing ${my_file}..."
    cat "${my_file}" | wc -l > result.txt
    """
}

workflow {
    Channel.fromPath(params.input, type: 'file')
            | view
            | EXAMPLE_PROCESS
}
```

**Run the pipeline:**
```shell
nextflow run main.nf 
```

## Committing Changes

Writing files to a `lakefs://` path stages them on the branch, but they remain uncommitted until a commit is created.

### Automatic commit on workflow completion

Set `lakefs.autoCommit = true` and the plugin will automatically commit the branch backing the workflow's [output directory](https://www.nextflow.io/docs/latest/reference/config.html#outputdir) once the workflow completes successfully — no `workflow.onComplete` code needed in your pipeline:

```groovy
lakefs {
    apiUrl    = 'https://your-lakefs-server.example.com/api/v1'
    accessKey = 'YOUR_LAKEFS_ACCESS_KEY'
    secretKey = 'YOUR_LAKEFS_SECRET_KEY'
    autoCommit = true
}

outputDir = 'lakefs://my-repo/output-branch/path/to/'
```

The work directory (`bucketDir`, or `workDir`) is switched separately, with `lakefs.autoCommitWorkDir`, and that one is **on by default**: a `lakefs://` work directory is committed at the end of a successful run unless you set `autoCommitWorkDir = false`. If both directories are on the same branch, the branch is committed when either option is on (a branch is committed as a whole).

| | `autoCommit` (default `false`) | `autoCommitWorkDir` (default `true`) |
|---|---|---|
| Commits | the branch of `outputDir` | the branch of `bucketDir` / `workDir` |

The commit message is `params.lakefs_commit_message` when it is given, since — unlike the lakeFS connection settings above — it's specific to a single run rather than the environment:

```shell
nextflow run main.nf --lakefs_commit_message "my commit message"
```

Without it the plugin generates one from the run: `Nextflow run '<run name>' of <pipeline>@<revision> (session <session id>)`.

If the directory isn't a `lakefs://` path, no commit is attempted. If the workflow doesn't complete successfully, the output directory is not committed, and the work directory is committed only through its run branch (see below).

#### A `lakefs://` work directory

A `lakefs://` work directory (`-work-dir`, or `bucketDir` with an executor that supports it) is used by the tasks Nextflow runs itself: `exec:` processes, and the files it stages and publishes. Nextflow's local executor refuses a work directory that is not a POSIX file system, so a script (`script:`/`shell:`) process cannot use a `lakefs://` work directory with it. Task inputs that are `lakefs://` paths are cached for `-resume` like any other path.

#### Run branches: several runs on one branch

Runs that share a branch and commit it would interfere: a lakeFS commit takes everything on the branch (also what another run has only half written), concurrent commits on one branch collide, and lakeFS refuses to merge into a branch with uncommitted changes. So a run that commits a directory (`autoCommit`, `autoCommitWorkDir`) does not write to the branch you named:

1. When the run starts, the plugin creates a hidden branch `nf-<session id>-<branch>-<run id>` from the branch of each directory it commits (one branch if they are the same). The run id is 8 random hex characters, the same for all run branches of one run. A run branch belongs to one run only: it is always created new and never reused, so runs that share a session id (for example several pipelines launched with the same `-resume <session id>` to share a cache) do not interfere.
2. During the run everything written to those `lakefs://` paths lands on the run branch. The paths the pipeline sees do not change: same URI, same branch name.
3. When the workflow succeeds, the run branch is committed, merged into the branch you named, and deleted.
4. When the workflow fails, no run branch is kept for a later run:
   - a run branch that holds only the work directory is committed and merged like a successful one, with the message `<commit message> (failed run)`, and deleted. The tasks that finished are on the named branch, where a resumed run finds them;
   - a run branch that holds the output directory (also when the work directory is on the same branch) is deleted without merging, so the branch you named never gets the output of a failed run. A resumed run publishes it again.
5. When a merge cannot be done (a conflict, or it keeps being refused), the run branch is kept and the plugin also creates a visible branch `<run branch>-failed` at the same commit and names it in the error. The run branch is hidden (it does not show in the list of branches) and lakeFS cannot change that flag on an existing branch, hence the visible copy. Merge or delete these branches yourself; no later run uses them.
6. A run that is killed before it ends (the process or its machine stops) leaves its hidden run branch behind. To list hidden branches, ask the lakeFS API for `show_hidden=true`; delete the ones of runs that are no longer running.

Consequences:
- Until the merge, the branch you named does not have the output of the run. Anything that reads that branch by name from outside the plugin during the run (another tool, a task using its own lakeFS client) sees the old content. If your pipeline needs that for a directory, switch its option off and commit yourself.
- For a directory whose option is off nothing of this applies: paths are written directly to the branch they name. Several runs can write to one uncommitted branch safely; they should not both commit it.
- Do not mix the two on one branch: a run that writes directly leaves the branch with uncommitted changes, and the merge of a committing run into it is refused (it is retried a few times, then the run branch is kept and an error is logged).
- If two runs write different content to the same path of an output directory, the merge of the second one reports a conflict; its run branch is kept so nothing is lost.
- A work directory is merged with lakeFS's `dest-wins` strategy. Runs that share a session id give a task the same work directory, so two of them that run the same task at the same time write the same paths (logs, timestamps differ). The copy already on the branch is kept and the rest of the second run is merged; either copy is a valid run of the task. A branch that holds the output directory too is merged without a strategy.

### Committing manually

The plugin also exposes a `lakefsCommit(path, message)` function that pipelines can call directly, for finer-grained control (e.g. committing multiple branches):

```groovy
workflow.onComplete {
    if (workflow.success) {
        lakefsCommit(params.output_dir, params.lakefs_commit_message)
    }
}
```

`path` can be any `lakefs://<repo>/<branch>/...` URI on the branch you want to commit; only the repository and branch components are used. `lakefsCommit` returns the created commit ID. When the branch has a run branch (see above), `lakefsCommit` finishes it: commit, merge and delete, returning the reference of the merge.

## Support & contributions

This Nextflow plugin is currently published for **read-only usage**.

## License

This plugin is licensed under the [Apache License 2.0](LICENSE).
