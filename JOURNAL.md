# Journal

Newest interval first. The remaining work list is at the top.

## Remaining work

1. Inspection: status, current branch, branches, log, show, diff, diff
   statistics, changed files, revision resolution, remotes, tags, worktrees,
   configuration.
2. Mutations: see the phases in the first interval's objective.
3. Contract review: generative tests for parsers and output contracts,
   capability metadata, workflow examples.

## For the owner

- No remote is configured. CI has not run on GitHub.
- There is no license file.

## Interval 1: foundation (2026-12-16)

- Library: clj-git
- Objective: a project with process execution, structured errors and option
  contracts that later operations build on. Later phases are inspection,
  mutations (init, clone, branches, staging, commit, fetch, pull, push, merge,
  cherry-pick, stash, worktrees, tags) and contract review.
- Implemented: `exec`, `repository`, `discover`, `error-data`,
  `clj-git.schema`, the option checker, CI configuration and documentation.
- Verification: `bb ci` passes. Format and lint are clean. 12 tests with 88
  assertions pass on Babashka 1.13.231 and on JVM Clojure 1.12.5 with Java 21.
- Open problems: output that is not UTF-8 loses data.
- Decisions: recorded in `docs/DESIGN.md`. The main ones are exceptions with
  EDN data, closed option schemas checked without Malli, and removal of
  inherited `GIT_DIR` style variables when `:cwd` is given.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: the same foundation for clj-gh, then `status` here.
