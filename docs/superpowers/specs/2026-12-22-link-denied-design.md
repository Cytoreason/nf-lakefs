# A link lakeFS refuses fails the run (nf-lakefs 0.9.0)

## Intent
Cyto-cc runs use several scopes (test, public, ...). A scope's repository may link to objects in another scope's
bucket only when that scope is allowed to (test may use public, not the reverse). lakeFS already enforces this: a
link outside the repository's own storage needs `fs:ImportFromStorage` on `arn:lakefs:fs:::namespace/<address>`
(plus `fs:WriteObject`). nf-lakefs hid that decision: on a refused link (HTTP 401/403) it logged at debug level and
copied the data instead, so a scope boundary lakeFS had just enforced was crossed anyway, silently, whenever the
runner could read the source in the cloud.

## Goals
- A link refused by lakeFS with 401 or 403 fails the transfer with a clear error naming the source, the target and
  lakeFS's reason (e.g. "not allowed to fs:ImportFromStorage").
- lakeFS policy is the only gatekeeper that has to be configured: `allowedSchemaBucketsForLinking = ['*']` makes
  nf-lakefs attempt every link and leaves the decision to lakeFS.

## Non-goals / anti-goals
- No new config property. A refusal failing the run is the only behaviour (decided: a deny from lakeFS fails the
  pipeline anyway). There is no switch back to the copy fallback.
- `allowedSchemaBucketsForLinking` keeps its semantics but is **deprecated**: a configured list naming buckets logs
  a deprecation warning pointing to `fs:ImportFromStorage` and `['*']`. `['*']` itself is the recommended setting
  (info log, no warning). It is not removed in a patch.
- A refusal must never be turned into a copy by nf-lakefs.

## Behaviour
- `LinkDeniedException` (extends `java.nio.file.AccessDeniedException`) is thrown by `upload()` and `copyObject()`
  when `linkPhysicalAddress` answers 401 or 403.
- Every other outcome is unchanged: other API errors (e.g. 400 "address is not signed" for an address inside the
  repository's own namespace) still fall back to a copy, and sources the whitelist skips never attempt a link.

## Approaches
1. Throw on 401/403, no option (chosen). Smallest change; matches "a deny fails the pipeline anyway".
2. A config switch `onLinkRejected = deny | copy`. Rejected: more surface, and a `copy` setting recreates the silent
   scope leak this change exists to close.
3. Fail on every refused link. Rejected: 400 for an address inside the repo's own namespace is expected and handled
   by copying.

## Compatibility
Breaking for a 0.8.1 user whose key lacks `ImportFromStorage` for a bucket the whitelist includes: it used to copy,
now it fails. Released as 0.9.0 (a minor bump while on 0.x: it is breaking); documented in the README.

## Consumers
nf-cytocc (0.5.1) must let `LinkDeniedException` through (its native copy catches everything and falls back to a
signed-URL download, which would write the bytes into the lakeFS target anyway) and whitelists `['*']`.
