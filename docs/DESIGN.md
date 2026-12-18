# Design

clj-git and clj-gh follow the same conventions. Change them in both.

## Calls

- An operation is a function of one options map. There is no global state and
  no dynamic configuration.
- Option schemas are closed. An unknown key is an `:invalid-options` error, so
  a misspelled option cannot be ignored.
- Options are checked before a process starts.
- Functions that change something end in `!`.
- Predicate keys end in `?` and hold booleans.
- The type of a result does not depend on an option's value.

## Results

- Results are maps, vectors, strings, numbers, booleans and keywords. They
  survive a round trip through `pr-str` and `clojure.edn/read-string`.
- `nil` means that there is no value. A missing key means that the operation
  did not ask for it. An empty collection means that there are no items.
- Some keys apply only to some items, such as `:orig-path` for renamed files.
  They are present on those items only, and the docstring says so.
- Dates are ISO 8601 strings, which keep the original offset.
- Names are unabbreviated: `:oid` is a full object id.

## Changes

- A function that creates something returns it: `init!` the repository and
  `commit!` the commit. Others return nil.
- What to change is always explicit. `stage!` needs `:paths` or `:all?`.
- Nothing is forced. Existing branches and tags do not change, and local changes
  are not overwritten.
- `switch!` takes only local branches. `git switch` can create one from a remote
  branch with the same name, which would be a hidden effect.
- A merge conflict is an error, so that a caller cannot miss it. The library
  does not end the merge.
- Nothing is retried. After a `:timeout` error the change can be complete,
  partial or absent, and a lock file can remain. Inspect the repository before
  another attempt.
- An error does not always mean that nothing changed. The docstring names the
  cases that are known.
- The commit message goes to standard input. Configuration cannot change its
  clean-up or its encoding, and no editor starts.
- Hooks, signing and identity work as configured.

A cherry-pick that stops, for a conflict or because the branch has the changes
already, also stays in progress. The library does not skip or abort it.

Stashes are addressed by `:index`, as git does. The number changes when another
process adds or removes a stash, so `stash-drop!` has no default.

## Remotes

- `fetch!` and `push!` need `:remote`, and `push!` needs `:refspecs`. Git's
  defaults depend on the branch and on several settings.
- A plain refspec cannot force or delete. `:force-with-lease` needs the expected
  commit. Without it, git compares with the remote-tracking branch, which a
  fetch in the background can move.
- `push.followTags` does not apply, so that the refspecs say what is pushed.
- Git can update some refs and reject others. That is an error, and `:updates`
  in its data has the result for every ref.
- Submodules are not cloned or fetched.
- `pull!` needs `:remote` and `:branch`, and `pull.rebase` does not apply. The
  default `:fast-forward` is `:only`, because a merge commit should be a
  decision.

## Work trees

- `add-worktree!` takes only local branches, as `switch!` does.
- The path of a work tree is relative to `:cwd`, like the path of a new
  repository. Other paths are relative to the top of the work tree.

## Paths

Every path in an option or a result is relative to the top of the work tree,
whatever `:cwd` is. The output of one operation can then be the input of
another. This differs from the git command, which resolves path arguments from
the current directory. An absolute path inside the work tree also works.

Paths are literal. `*` and `:` have no special meaning. An empty `:paths` is an
error, because git would read it as no limit.

## Revisions

A revision cannot start with `-` or contain a line break. `resolve-rev` sends it
through standard input. `log` passes it before `--`, so git never reads it as an
option or a path.

## Diffs

- One git command returns the file list, the line counts and the patch. Paths
  come from the NUL-separated file list, because git quotes them in the patch.
  Patch sections are matched to files by position, and a different number of
  sections is an error.
- The line counts in a hunk header decide where the hunk ends. Content that
  looks like a header is read as content.
- A conflicted file has the status `:unmerged` and no hunks. Git's default is a
  combined diff, which has a different structure.
- `show` compares a merge with its first parent.
- `:from` and `:to` each name one object. A range in `:from` would change what
  is compared without an error.

## User configuration

Options that are not given follow the user's git configuration where it changes
which items are reported, such as `status.showUntrackedFiles`. Configuration
cannot change the form of a result, and cannot do what an option of the function
asks for, such as `log.follow`. It also cannot make `fetch!` replace a local
branch or delete a local tag. Rename detection is always on unless an option
turns it off.

`bb test-config` runs all tests with the settings in `test/user.gitconfig`. Add a
setting there when it can change what an operation does.

## Credentials

- URLs can contain passwords and tokens. They are removed from errors, and from
  the results of `remotes` and `config`.
- `config` also removes values by the name of the key, such as `extraheader` or
  a name that contains `token`. The entry has `:redacted? true`. A secret under
  another name is not detected.
- `exec`, `show-file`, diffs and commit messages return what git prints.

## Processes

- Arguments are vectors. No shell is involved.
- Standard input is empty unless an operation sends something, and
  `GIT_TERMINAL_PROMPT=0`, so git cannot wait for a person. Credential helpers
  and SSH agents work as usual.
- `LANGUAGE=C` keeps messages untranslated for error classification. `LC_ALL`
  is not set, because hooks inherit it and it would change their character set.
- With an explicit `:cwd`, inherited variables such as `GIT_DIR` and
  `GIT_INDEX_FILE` are removed. Git sets them for hooks, and they would take
  priority over `:cwd`. Without `:cwd` they apply as they do for git.
- Input and output are UTF-8. Bytes that are not valid UTF-8 are replaced.
  `show-file` returns file content, so it checks this and throws `:not-text`.

## Errors

- Errors are exceptions, because most callers cannot continue without the
  result. The data matches `ErrorData` in the schema namespace.
- `:type` identifies the library and `:kind` the category. Classification uses
  the exit status and stderr, and stdout where git explains a failure there. An
  unrecognized failure is `:command-failed`.
- Each of the `:problems` with options has the key in `:path`, what is expected in
  `:message`, and the schema in `:expected`. It does not have the value.
- A pattern in a schema has its text in `:error/message`, which Malli also uses. A
  test fails for a pattern without one.
- Parsers check the form of ids, object types, percentages and other fixed values.
  Output in another form is `:parse-failed` and not data that looks correct. From
  an operation with `!`, this error can come after the change was made. Inspect
  the repository before another attempt.

## Contracts

- Schemas are Malli syntax in plain data, without a dependency on Malli.
- A small checker in `impl/check.clj` interprets the subset that options use. A
  property test compares it with Malli for every options schema.
- Public functions carry `:malli/schema` metadata. A test goes through all of them
  and compares the docstring with the schema. Another test calls each one with
  random valid options, and checks that no value can be read as a flag.
- `:clj-git/effect` metadata is `:read`, `:write`, `:destructive`, `:unknown` or
  `:none`. Every name that ends in `!` is `:write` or `:destructive`, and only
  those. `:destructive` means that a call can discard work that git cannot
  easily give back: changes that were not committed, untracked or ignored
  files, a stash, or commits that nothing else refers to. `exec` is `:unknown`,
  because it runs any git command. A test checks this for every public var.
- A `:write` function whose options can make one call destructive lists those
  keys in `:clj-git/destructive-options`, such as `#{:force-with-lease}`. A
  call without them is a `:write`. A destructive option is never a default.
- Not destructive: removing a remote-tracking branch (`:prune?`), because the
  commits are on the remote; and replacing a staged version of a file with the
  version in the work tree (`unstage!`, `stash-pop!` without `:staged?`),
  because the change itself stays.
- The metadata is enough for documentation, validation and a list of operations.
  Descriptions of single options are only in the docstrings. They are not copied
  to the schemas, because there would be two texts to maintain.

## Duplication between the libraries

The checker, process runner and error builder exist in both libraries. They
stay separate until the copies show which parts are the same.
