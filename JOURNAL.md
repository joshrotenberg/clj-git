# Journal

Newest interval first. The remaining work list is at the top.

## Remaining work

Plan for 0.1.0. The owner chose on 2026-12-18 to add what banco needs first:
see the newest interval.

1. Choose a license, and add it with a changelog.
2. Choose how to publish. Proposal: git tags, and Clojars later.
3. Review of the names, option keys and forms of results of the whole API.
4. Run the suite with Git 2.41, the oldest version that the README names.
5. Install the tag in an empty project on both runtimes, then publish the release.

## For the owner

- The remote is `joshrotenberg/clj-git` on GitHub, since 2026-12-17.
- CI passes on Linux and macOS.
- There is no license file.

## Interval 23: effects and commits of some paths (2026-12-18)

- Library: clj-git
- Objective: a caller can admit operations by effect, and banco can replace its
  own `commit-paths!` with `commit!`.
- Acceptance: every public var has `:clj-git/effect`, and a test checks the rule
  for names with `!`. `commit!` with `:paths` commits those paths only, from the
  work tree, and leaves other staged changes staged.
- Implemented: `:clj-git/effect` (`:read`, `:write`, `:destructive`, `:unknown`,
  `:none`) and `:clj-git/destructive-options` (`push!` has
  `#{:force-with-lease}`). `:destructive`: `stash-drop!`, `remove-worktree!`,
  `abort-merge!`, `abort-cherry-pick!`. `commit!` takes `:paths` (`--only`).
- Decisions: the owner chose on 2026-12-17 that destructive operations are
  supported, behind explicit options and marked by this metadata. clj-gh has
  `:clj-gh/effect` without `:destructive`; it adds the value with its first
  delete.
- Verification: `bb ci` passes, 83 tests with 3296 assertions on each runtime.
- Also: `delete-branch!` (`:force?` is a destructive option), `count-commits`,
  `ahead-behind`, and the new error kind `:not-merged`. `fetch!` already returned
  `FETCH_HEAD` for a refspec without a destination; the docstring and a test now
  say so, because banco fetches `pull/N/head` this way.
- Review: an independent review found that `fetch!` accepted `+main:mine`, which
  can replace a local branch (now rejected), that git 2.41 and 2.42 write
  "The branch" with a capital letter, that `commit!` with `:paths` fails during a
  merge (`:operation-in-progress`), and that `@{-1}` names a branch. All fixed
  with tests. DESIGN.md now says what does not count as destructive.
- Next: banco replaces `banco.git` with these functions.

## Interval 22: known limits and the plan for 0.1.0 (2026-12-17)

- Library: both
- Objective: a user can read the limits without the journal.
- Acceptance: the README has the limits that change what a user does, and the work
  that remains is a list in order.
- Implemented: "Known limits" in the README, and the list above.
- Verification: `bb ci` passes locally, 79 tests with 2946 assertions. CI passed for
  the interval before this one on Ubuntu and macOS, with Git 2.56.1.
- Open problems: 2.41 comes from the documentation of Git and was never tested.
- Commit: pull request.
- Next: the decisions in the list above.

## Interval 21: end of a JVM program (2026-12-17)

- Library: both
- Objective: a JVM program that uses the library can exit at once.
- Acceptance: the delay is measured, and the README says how to avoid it.
- Implemented: a paragraph in the README.
- Found: after one call, a JVM program took 60 seconds to exit, because the
  threads that read the output of the process are agent threads. With
  `(shutdown-agents)` at the end it took less than one second.
- Verification: measured with `clojure -M` before and after. Also, 200 parallel
  calls of `status`, `log` and `branches` of clj-git gave equal results on both
  runtimes, and the libraries compile without reflection warnings. `bb ci` passes.
- Decisions: the library does not stop the threads, because the program can use
  them for other work. `clojure.java.shell` has the same behavior and advice.
- Commit: pull request, from this interval on.
- Next: the plan for 0.1.0.

## Interval 20: language of the user (2026-12-17)

- Library: both
- Objective: results do not depend on the environment of the user.
- Acceptance: `bb ci` passes in a new clone with an empty home directory and only
  the variables of a CI runner. The suites pass with a Turkish locale. A test in
  each library fails without the change.
- Implemented: `config` makes a key lower case with `Locale/ROOT`.
- Found: with a Turkish locale, `config` with a `:key` such as `INIT.defaultBranch`
  used a key that git never prints, because the lower case of `I` is not `i`.
- Verification: `bb ci` passes on both runtimes and with the user configuration.
  79 tests with 2946 assertions in each run, also with a Turkish locale. The run
  in the clean environment passed before this change.
- Open problems: the clean environment was on macOS, so it does not replace a run
  on Linux.
- Commit: merged to local `main`. Not pushed.
- Next: a last review of both repositories.

## Interval 19: errors of HTTP remotes (2026-12-17)

- Library: clj-git
- Objective: the errors of `clone!`, `fetch!`, `pull!` and `push!` for an HTTP
  remote are tested with the real git, and not only with example messages.
- Acceptance: each operation is tried with HTTP 401, 403, 404, 429, 500, 503, a
  closed connection and a web page, with and without a password in the URL. The
  `:kind` is right, the password is nowhere in the exception, and no ref, commit
  or directory changed.
- Implemented: `http_test.clj`, with a server on the loopback address. The test
  needs no network and does not use credential helpers.
- Found: when the URL is a web page, the error was `:command-failed`. It is now
  `:remote-not-found`, as for a local path that is not a repository. The other
  kinds were right, and no password was found.
- Verification: `bb ci` passes on both runtimes and with the user configuration.
  78 tests with 2945 assertions in each run. The case of the web page failed
  before the change.
- Open problems: git accepts an empty or one-line answer as a repository without
  commits, so `clone!` then succeeds. SSH errors, apart from a refused connection,
  are still only tested with example messages. Successful transfers are tested
  with local paths, not over HTTP.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: a last review of both repositories.

## Interval 18: user configuration (2026-12-17)

- Library: clj-git
- Objective: operations do what their docstrings say with any user configuration.
- Acceptance: all tests also pass with a git configuration that sets 75
  options that can change output or behavior. This run is part of `bb ci`.
- Implemented: `test/user.gitconfig` and `bb test-config`. The arguments now fix
  the settings below.
- Found, each confirmed by a failing test before the change:
  - With `fetch.showForcedUpdates=false`, `fetch!` with a refspec such as
    `main:mine` replaced a local branch that had other commits. It should throw
    `:rejected`. Forced updates were also reported as `:fast-forward`.
  - With `fetch.pruneTags=true`, `fetch!` with `:prune?` deleted tags that only
    existed locally.
  - With `stash.index=true`, `stash-apply!` and `stash-pop!` staged changes without
    `:staged?`.
  - With `log.follow=true`, `log` followed renames without `:follow?`.
  - With `rerere.enabled=true`, the message of a conflict was a note about rerere.
    The `:kind` was correct.
- Verification: `bb ci` passes on both runtimes and with the configuration. 77
  tests with 2813 assertions in each run.
- Open problems: settings that are not in the file are not tested, such as those
  of one remote or branch. `merge.ff`, `branch.autoSetupMerge`, signing and hooks
  apply on purpose, and the docstrings say so.
- Decisions: tags are never pruned, also when the user configured it, because the
  function does not say that it deletes them.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: the same review for clj-gh, with the configuration and environment of gh.

## Interval 17: messages for invalid options (2026-12-17)

- Library: both
- Objective: the error for an invalid option says what is expected, in words.
- Acceptance: no message shows a pattern or a schema for an option. Every pattern
  in an options schema has a text, and a test enforces it. Problems have the text
  as data in `:message`. Malli gives the same text for a pattern. Values are still
  not in the error.
- Implemented: `:error/message` on the patterns, and texts for the other types in
  the checker. Example: `[:repo] must be owner/name or host/owner/name`.
- Verification: `bb ci` passes on both runtimes. 76 tests with 2801 assertions.
- Open problems: for an option with alternatives the text repeats "must be".
  Rules between options are still only in docstrings and their own errors.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of docstrings.

## Interval 16: README examples (2026-12-17)

- Library: both
- Objective: an example in the README that a reader copies is accepted.
- Acceptance: a test reads every call in the README and checks that the function
  exists and that the options match its contract. Every public function is in the
  README, and links to files have a target.
- Implemented: `readme_test.clj`, and the README changes that it asked for.
- Found: `stash-apply!` and `stash-drop!` were not in the README.
- Verification: `bb ci` passes on both runtimes. 75 tests with 2656 assertions.
- Open problems: the results after `;; =>` are not checked, and neither are rules
  between options.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of docstrings and error messages.

## Interval 15: with clj-gh (2026-12-17)

- Library: both. The example and the report are in clj-gh, interval 14.
- Implemented here: the docstring of `push!` says what to do when a branch and a
  tag have the same name.
- Verification: `bb ci` passes on both runtimes.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of the whole API and the documentation.

## Interval 14: workflow examples (2026-12-17)

- Library: clj-git
- Objective: show that operations compose as data, with programs that people can
  use, and find what is missing when they do.
- Acceptance: one program that reads and one that changes and cleans up. Both run
  as a function on both runtimes and from a shell, use only the public API
  without `exec`, and are part of `bb ci`.
- Implemented: `release_notes.clj`, `merge_preview.clj` and their tests.
- Verification: `bb ci` passes on both runtimes. 72 tests with 2496 assertions.
  For three real repositories, which were only read, the number of commits since
  the last release is the one that `git rev-list` gives.
- Found: after a hook stops the commit of `merge!`, the merge is in progress. The
  docstring did not say so, and now does. The first version of the preview left
  its work tree behind in this case.
- Found: the first version of the release notes used the position of the tag in
  the log, and missed older commits that were merged after the release.
- Open problems: the shell commands need the directory of clj-git, because the
  library is not published.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: an example for clj-gh, and one with both libraries.

## Interval 13: damaged output (2026-12-17)

- Library: clj-git
- Objective: never return wrong data without an error when the output of git is
  cut off or has another form.
- Acceptance: for 26 operations, recorded output with one random change gives
  data that matches the contract or a structured error, and no other exception.
- Implemented: `damage_test.clj`, and stricter parsers for ids, object types,
  flags, scopes, percentages, empty paths and the separators between records.
  `resolve-rev` now tells output it cannot read from a missing object.
- Verification: `bb ci` passes on both runtimes. 70 tests with 2484 assertions,
  with 300 cases for each operation. Two more runs on Babashka with 3000 cases
  each passed. With the old parsers the test fails for 20 of the 26 operations.
- Bug found: `remotes` gave `:parse-failed` for a URL with a line separator such
  as U+2028. The patterns for `fetch!` and `push!` had the same fault. All three
  are fixed.
- Review: the first version of this change refused a configuration key with such
  a character. It also had no case for a submodule commit that is not in the
  repository. Both were found before the commit and have tests.
- Open problems: damage that still has a valid form, such as one changed digit in
  an id or a missing last record, cannot be detected. Operations that print no
  data, such as `stage!`, are not in the test.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: the same test for clj-gh.

## Interval 12: metadata and random options (2026-12-17)

- Library: both
- Objective: find out whether function metadata can serve documentation,
  validation and discovery, and keep it correct.
- Acceptance: a test finds every public function through its namespace. It fails
  when an option has no documentation, when a documented option does not exist,
  or when a value from the options can be read as a flag.
- Implemented: `metadata_test.clj` and `generate.clj` in the tests, and a
  contract for `error-data`. The docstring of `patch` now names all its options.
- Verification: `bb ci` passes on both runtimes. 67 tests with 2382 assertions. With
  `--` and the check for a leading dash removed on purpose, the new test failed
  for `create-branch!`, `switch!` and `add-worktree!`.
- Result: the metadata is enough, and a registry is not needed. The README has an
  example. Descriptions of single options are only in docstrings.
- Open problems: strings in the test come from a fixed list. Rules between
  options, such as `:paths` or `:all?`, are in docstrings and not in schemas.
- Open problems of the test: it stops at the first process, so it does not see
  the last command of `add-worktree!` with `:branch`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: random input for the parsers.

## Interval 11: work trees and pull (2026-12-17)

- Library: clj-git
- Objective: the last group of mutations in the brief.
- Acceptance: work with changes is never removed. A pull does not rebase or make
  a merge commit without a request. No branch appears that the caller did not
  name. Errors leave refs and work trees as they were.
- Implemented: `add-worktree!`, `remove-worktree!`, `pull!`.
- Verification: `bb ci` passes on both runtimes. 63 tests with 1701 assertions
  on temporary repositories.
- Open problems: removing a work tree deletes ignored files, as git does. To
  remove the main work tree is `:command-failed`. `pull!` does not say whether
  the fetch or the merge failed, except through the kind of error.
- Decisions: see the Remotes and Work trees sections of `docs/DESIGN.md`. There
  is no operation to lock, move or prune work trees.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: the contract review for both libraries.

## Interval 10: clone, fetch and push (2026-12-17)

- Library: clj-git
- Objective: exchange commits with a remote repository.
- Acceptance: the remote and the pushed refs are explicit. Nothing is forced or
  deleted without a request. A partial result is visible. Credentials in a URL
  do not appear in errors. Tests do not use the network.
- Implemented: `clone!`, `fetch!`, `push!`, and the error kinds
  `:remote-not-found`, `:remote-unavailable`, `:access-denied` and `:rejected`.
- Verification: `bb ci` passes on both runtimes. 61 tests with 1555
  assertions. The tests compare refs in local bare repositories before and after
  each error, and use a closed local port for connection errors.
- Open problems: `:access-denied` is only tested with example messages, because it
  needs a server. ssh
  can ask a question on a terminal, and only `:timeout-ms` limits that. After
  `:timeout`, `clone!` can leave a partial directory.
- Decisions: see the Remotes section of `docs/DESIGN.md`. There is no operation
  to delete a remote branch, because the brief does not ask for one.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: labels, milestones, releases and workflow dispatch in clj-gh. Then work
  trees and pull here.

## Interval 9: cherry-pick and stash (2026-12-17)

- Library: clj-git
- Objective: cherry-pick one commit, and save and restore local changes.
- Acceptance: a conflict is an error and is not resolved. A stash that cannot be
  applied is kept. Local files are not overwritten. The loss of a stash needs an
  explicit index. No operation opens an editor.
- Implemented: `cherry-pick!`, `abort-cherry-pick!`, `stashes`, `stash!`,
  `stash-apply!`, `stash-pop!`, `stash-drop!`.
- Verification: `bb ci` passes on both runtimes. 58 tests with 1376
  assertions. The tests check files, HEAD and the stash list after errors.
- Open problems: when an untracked file is in the way, git can restore the other
  files of a stash before it fails. A second process can change the stash numbers
  between `stashes` and `stash-drop!`. `abort-cherry-pick!` without a cherry-pick
  in progress is `:command-failed`.
- Decisions: `cherry-pick!` takes one commit, so that its result is one commit.
  See also the Changes section of `docs/DESIGN.md`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: pull request mutations in clj-gh, tested only with the fake gh. Then work
  trees, clone, fetch, pull and push here.

## Interval 8: branches, tags and merge (2026-12-17)

- Library: clj-git
- Objective: create and switch branches, create tags, and merge.
- Acceptance: nothing existing is replaced. A failed operation changes nothing,
  except for a merge conflict, which leaves the merge in progress. No operation
  opens an editor. The kind of merge is part of the result.
- Implemented: `create-branch!`, `switch!`, `create-tag!`, `merge!`,
  `abort-merge!`, and the error kinds `:already-exists`, `:branch-in-use`,
  `:would-overwrite`, `:not-fast-forward` and `:operation-in-progress`.
- Verification: `bb ci` passes on both runtimes. 56 tests with 1184
  assertions. The tests compare refs and files before and after each error.
- Open problems: an invalid name such as `a..b` is `:command-failed`. Signed
  tags and commits are not tested. With `merge.autoStash`, the effect of the
  stash is not part of the result.
- Decisions: see the Changes section of `docs/DESIGN.md`. There is no operation
  to delete a branch or a tag, because the brief does not ask for one.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: issue and comment mutations in clj-gh, tested only with the fake gh.
  Then cherry-pick, stash and work trees here.

## Interval 7: init, stage and commit (2026-12-17)

- Library: clj-git
- Objective: the first operations that change a repository.
- Acceptance: the selection is explicit. A message is never read as an option, a
  comment or another encoding. A failed operation leaves HEAD and the index as
  they were, except where the docstring says otherwise. Conflicts are not
  resolved without a request.
- Implemented: `init!`, `stage!`, `unstage!`, `commit!`, and the error kinds
  `:path-ignored`, `:nothing-to-commit`, `:conflict` and `:no-identity`.
- Verification: `bb ci` passes on both runtimes. 52 tests with 950 assertions.
  The tests check the repository with git itself, also after errors.
- Open problems: with an ignored path, git stages the other paths and then
  fails. `commit!` reads the commit after it is made, so an error there would
  hide a commit that exists.
- Decisions: see the Changes section of `docs/DESIGN.md`. There are no options
  for another author or for skipping hooks. Use `:env` or `exec`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: labels, milestones and search in clj-gh. Then branches, tags and merge
  here.

## Interval 6: work trees, remotes and configuration (2026-12-17)

- Library: clj-git
- Objective: complete the inspection operations.
- Acceptance: main, linked, bare, detached, locked and prunable work trees are
  distinct. Remote URLs are those that git uses. Keys without a value, with an
  empty value and missing keys are distinct. Results contain no credentials.
- Implemented: `worktrees`, `remotes`, `config`, and `impl/redact.clj`.
- Verification: `bb ci` passes on both runtimes. 47 tests with 760 assertions.
- Fixed: a URL password that contains `@` was only partly removed from errors.
  The same fix is in clj-gh.
- Open problems: `config` cannot detect a secret under an ordinary name. Values
  are strings as written, without conversion to booleans or numbers.
- Decisions: `config` has no scope option. Every entry has its `:scope`, so a
  caller can filter. `exec` is not redacted.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: repositories, workflow runs and releases in clj-gh. Then mutations here,
  starting with init, stage and commit.

## Interval 5: show, file content, branches and tags (2026-12-17)

- Library: clj-git
- Objective: read single commits, file content and refs.
- Acceptance: root commits, merges and empty commits work. Binary content is
  never changed without an error. Upstream counts are correct when equal, ahead,
  behind and gone. Annotated and lightweight tags are distinct.
- Implemented: `show`, `show-file`, `branches`, `tags`, and the error kinds
  `:path-not-found` and `:not-text`.
- Verification: `bb ci` passes on both runtimes. 41 tests with 645 assertions.
- Open problems: `show` runs git three times. `diff`, `patch` and `show` still
  replace bytes that are not UTF-8.
- Decisions: `show-file` returns base64 text for binary files, because a byte
  array is not EDN. `show` uses the first parent of a merge, because git's
  combined diff has another structure.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: pull requests in clj-gh. Then remotes, worktrees and configuration here,
  which completes inspection.

## Interval 4: diffs (2026-12-16)

- Library: clj-git
- Objective: compare the index, the work tree and revisions.
- Acceptance: every kind of change, conflicts, unusual names and repositories
  without commits. Applying the hunks to the old lines gives the new lines, also
  when content looks like patch syntax. The patch text applies to the same tree.
  User configuration does not change the result.
- Implemented: `changed-files`, `diff-stat`, `diff`, `patch`.
- Verification: `bb ci` passes on both runtimes. 34 tests with 519 assertions,
  including a property test of hunks against real git.
- Open problems: content that is not UTF-8 is changed in `diff` and `patch`, so
  such a patch may not apply. `diff` reads the whole output into memory.
- Decisions: see the Diffs section of `docs/DESIGN.md`. There is no option to
  ignore whitespace yet. With `-w`, git 2.54 leaves a file with only whitespace
  changes out of the whole output, so the parser should not need a change.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: issues in clj-gh, with the naming rules for normalized fields. Then
  show, branches and tags here.

## Interval 3: current branch, revisions and log (2026-12-16)

- Library: clj-git
- Objective: read HEAD, objects and history.
- Acceptance: correct for empty repositories, detached HEAD, merges, ranges,
  renames, empty messages and commits in another encoding. A revision cannot be
  read as an option or a path.
- Implemented: `current-branch`, `resolve-rev`, `log`, and the `:no-commits`
  error kind.
- Fixed: `status` ignored a truncated last record. It now throws
  `:parse-failed`.
- Verification: `bb ci` passes on both runtimes. 28 tests with 372 assertions.
- Open problems: git accepts any text for `:since` and `:until`. `status` still
  reads a branch named `(detached)` as a detached HEAD. `current-branch` does
  not.
- Decisions: `log` returns an empty vector for a branch without commits.
  `:message` is the whole message without its final newline.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: GraphQL in clj-gh. Then diff, diff statistics and changed files here.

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
