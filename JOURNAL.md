# Journal

Newest interval first. The remaining work list is at the top.

## Remaining work

1. Inspection: current branch, branches, log, show, diff, diff
   statistics, changed files, revision resolution, remotes, tags, worktrees,
   configuration.
2. Mutations: see the phases in the first interval's objective.
3. Contract review: generative tests for parsers and output contracts,
   capability metadata, workflow examples.

## For the owner

- No remote is configured. CI has not run on GitHub.
- There is no license file.

## Interval 2: status (2026-12-16)

- Library: clj-git
- Objective: report staged, unstaged, untracked and conflicted changes, and the
  branch, in every repository state.
- Acceptance: correct for empty, detached, ahead, behind and upstream-gone
  states, renames, type changes, conflicts and unusual file names. User
  configuration does not change the form. Reported paths work as options from
  any directory.
- Implemented: `status`, the path conventions, the `:no-work-tree` error kind,
  and rejection of NUL characters in arguments. Those reached the operating
  system before and were reported as a missing program.
- Verification: `bb ci` passes on both runtimes. 22 tests with 203 assertions,
  including property tests that any path survives parsing and that any text
  gives a map or nil.
- Open problems: a branch named `(detached)` is read as a detached HEAD, because
  git prints both the same way. The message for an invalid argument shows a
  regular expression.
- Decisions: paths are relative to the top of the work tree and literal. See
  `docs/DESIGN.md`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: reject NUL characters in clj-gh and add `api` there. Then the current
  branch, revisions and log here.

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
