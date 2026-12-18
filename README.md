# clj-git

Git as data, for Babashka and JVM Clojure. clj-git runs the `git` command and
returns plain Clojure maps, vectors and strings.

Status: in development. The API can change. No version is published.

## Requirements

- Git 2.41 or later. Tested with 2.54 and 2.56.
- Babashka, or JVM Clojure 1.12 with Java 21 (the versions CI covers)

The only dependency is `babashka.process`, which Babashka includes.

On the JVM, call `(shutdown-agents)` at the end of a program. Without it, the JVM
exits about 60 seconds after the last call, because `babashka.process` reads the
output on Clojure's agent threads. Babashka exits at once.

## Use

Add the library from a local checkout, in `deps.edn` or `bb.edn`:

```clojure
{:deps {clj-git/clj-git {:local/root "../clj-git"}}}
```

```clojure
(require '[clj-git.core :as git])

(git/repository {:cwd "/work/app/src"})
;; => {:root "/work/app"
;;     :git-dir "/work/app/.git"
;;     :common-dir "/work/app/.git"
;;     :bare? false
;;     :linked-worktree? false
;;     :object-format :sha1}

(git/discover {:cwd "/tmp"})
;; => nil
```

```clojure
(git/status {:cwd "/work/app"})
;; => {:branch {:name "main" :oid "9fceb02..." :detached? false :unborn? false
;;              :upstream "origin/main" :ahead 1 :behind 0}
;;     :staged [{:path "src/new.clj" :status :renamed
;;               :orig-path "src/old.clj" :similarity 100}]
;;     :unstaged [{:path "src/new.clj" :status :modified}]
;;     :untracked [{:path "notes.txt" :status :untracked}]
;;     :conflicted []
;;     :clean? false}
```

Paths are relative to the top of the work tree, in results and in options.

```clojure
(git/log {:cwd "/work/app" :rev "main..topic" :limit 1})
;; => [{:oid "9fceb02..." :tree "e7b03d7..." :parents ["de8f5d5..."]
;;      :author {:name "Ada" :email "ada@example.com"
;;               :date "2026-12-16T22:39:20-08:00"}
;;      :committer {...}
;;      :subject "feat: add parser"
;;      :message "feat: add parser\n\nDetails."}]

(git/resolve-rev {:cwd "/work/app" :rev "v1.0^{commit}"})
;; => {:oid "9fceb02..." :type :commit}

(git/current-branch {:cwd "/work/app"})
;; => {:name "main" :oid "9fceb02..." :detached? false :unborn? false}

(git/count-commits {:cwd "/work/app" :rev "main..topic"})
;; => 3

(git/ahead-behind {:cwd "/work/app" :rev "topic" :base "origin/main"})
;; => {:ahead 3 :behind 1}
```

Four operations compare states. They take the same options:

| Options | Compares |
|---|---|
| none | the index with the work tree |
| `:staged? true` | HEAD with the index |
| `:from` | a revision with the work tree |
| `:from` and `:to` | two revisions |

```clojure
(git/diff-stat {:cwd "/work/app" :from "main" :to "topic" :merge-base? true})
;; => {:files 1 :additions 1 :deletions 1}

(git/changed-files {:cwd "/work/app" :staged? true})
;; => [{:path "a.txt" :status :modified :old-mode "100644" :new-mode "100644"
;;      :binary? false :additions 1 :deletions 1}]

(git/diff {:cwd "/work/app" :staged? true})
;; => [{:path "a.txt" :status :modified ...
;;      :hunks [{:old-start 1 :old-lines 2 :new-start 1 :new-lines 2 :section ""
;;               :lines [[:context "one"] [:deleted "two"] [:added "2"]]
;;               :old-no-newline? false :new-no-newline? false}]}]
```

`patch` returns the same difference as text for `git apply`.

`show` returns a commit as in `log`, with its changes in `:files` as in `diff`.
`show-file` returns the content of a file in a revision:

```clojure
(git/show-file {:cwd "/work/app" :rev "v1.0" :path "README.md"})
;; => "# App\n..."
```

For a file that is not UTF-8 text, use `:encoding :base64`.

```clojure
(git/branches {:cwd "/work/app"})
;; => [{:name "main" :ref "refs/heads/main" :remote? false :oid "9fceb02..."
;;      :current? true :upstream "origin/main" :ahead 0 :behind 2
;;      :worktree "/work/app"}]

(git/tags {:cwd "/work/app"})
;; => [{:name "v1.0" :ref "refs/tags/v1.0" :oid "fb57f98..." :annotated? true
;;      :target {:oid "9fceb02..." :type :commit}
;;      :tagger {:name "Ada" :email "ada@example.com" :date "..."}
;;      :subject "Release 1.0"}]
```

```clojure
(git/worktrees {:cwd "/work/app"})
;; => [{:path "/work/app" :main? true :bare? false :oid "9fceb02..." :branch "main"
;;      :detached? false :locked? false :prunable? false}]

(git/remotes {:cwd "/work/app"})
;; => [{:name "origin" :fetch-url "https://example.com/app.git"
;;      :push-urls ["https://example.com/app.git"]}]

(git/config {:cwd "/work/app" :key "user.email"})
;; => [{:key "user.email" :value "ada@example.com" :scope :global
;;      :origin "file:/home/ada/.gitconfig"}]
```

`remotes` and `config` replace credentials with `REDACTED`.

Every operation takes one map. These options are common to all of them:

| Option | Meaning | Default |
|---|---|---|
| `:cwd` | Directory to run in | The directory of this process |
| `:env` | Environment variables to add | None |
| `:program` | Git executable | `"git"` |
| `:timeout-ms` | Stop git after this long | No limit |

### Changes

Functions that change a repository end in `!`.

```clojure
(git/init! {:path "/work/new" :initial-branch "main"})
;; => {:root "/work/new" :created? true ...}

(git/stage! {:cwd "/work/new" :paths ["README.md" "src"]})   ; or :all? true
(git/unstage! {:cwd "/work/new" :paths ["src"]})

(git/commit! {:cwd "/work/new" :message "Add a readme"})
;; => {:oid "9fceb02..." :subject "Add a readme" :parents [] ...}
```

`commit!` takes only what is staged, or with `:paths` only those paths as they
are in the work tree. Without changes it throws `:nothing-to-commit`.

```clojure
(git/create-branch! {:cwd "/work/app" :name "feat/x" :from "main"})
(git/switch! {:cwd "/work/app" :branch "feat/x"})
(git/delete-branch! {:cwd "/work/app" :name "old"})
(git/create-tag! {:cwd "/work/app" :name "v1.0" :message "Release 1.0"})

(git/merge! {:cwd "/work/app" :rev "feat/x" :fast-forward :never})
;; => {:result :merged :commit {:oid "4b825dc..." :parents ["..." "..."] ...}}
```

`merge!` throws `:conflict` when it needs a person. The merge stays in progress.
Resolve the `:conflicted` files of `status`, then use `stage!` and `commit!`, or
go back with `abort-merge!`.

```clojure
(git/cherry-pick! {:cwd "/work/app" :rev "feat/x~1"})
;; => {:oid "..." :subject "..." ...}

(git/stash! {:cwd "/work/app" :message "half done" :untracked? true})
;; => {:index 0 :oid "..." :subject "On main: half done" :date "2026-12-17T..."}
(git/stashes {:cwd "/work/app"})
(git/stash-pop! {:cwd "/work/app"})               ; apply and remove the newest
(git/stash-apply! {:cwd "/work/app" :index 1})    ; apply and keep
(git/stash-drop! {:cwd "/work/app" :index 1})     ; remove
```

`cherry-pick!` stops at a conflict in the same way. `abort-cherry-pick!` goes
back. `stash!` returns nil when there is nothing to save. A stash that cannot be
applied stays in the list.

### Work trees

```clojure
(git/add-worktree! {:cwd "/work/app" :path "../app-fix" :new-branch "fix" :from "main"})
;; => {:path "/work/app-fix" :branch "fix" :oid "..." :main? false ...}

(git/remove-worktree! {:cwd "/work/app" :path "../app-fix"})
```

`remove-worktree!` refuses when there are changes or untracked files. It deletes
files that git ignores, and keeps the branch.

### Remotes

```clojure
(git/clone! {:url "https://github.com/me/app.git" :path "/work/app"})

(git/fetch! {:cwd "/work/app" :remote "origin" :prune? true})
;; => [{:ref "refs/remotes/origin/main" :result :fast-forward
;;      :old-oid "..." :new-oid "..."}]

(git/push! {:cwd "/work/app" :remote "origin" :refspecs ["main"] :set-upstream? true})
;; => [{:from "refs/heads/main" :to "refs/heads/main" :result :created}]
```

```clojure
(git/pull! {:cwd "/work/app" :remote "origin" :branch "main"})
;; => {:result :fast-forward :commit {...}}
```

`pull!` never rebases. When both sides have new commits it throws
`:not-fast-forward`, unless `:fast-forward :allow` lets it merge.

`push!` sends only what `:refspecs` names. It throws `:not-fast-forward` when the
remote has other commits. `:updates` in the error data has the result for every
ref, because git can push some of them. To replace a branch, use
`:force-with-lease` with the commit that you expect on the remote.

Authentication is git's own, through ssh or a credential helper. Git does not
ask for a password on the terminal.

### Any git command

`exec` runs a command that the library does not cover. Arguments are a vector
and no shell is involved.

```clojure
(git/exec {:cwd "/work/app" :args ["rev-parse" "HEAD"]})
;; => {:args ["rev-parse" "HEAD"] :exit 0 :out "9fceb02...\n" :err ""}
```

It throws when git fails. With `:check? false` it returns the failed result.

### Errors

A failed operation throws an `ex-info`. `error-data` returns its data, or nil
for an exception from elsewhere.

```clojure
(try
  (git/repository {:cwd "/tmp"})
  (catch Exception e
    (:kind (git/error-data e))))
;; => :not-a-repository
```

The data is EDN. `:kind` is one of the keywords in `clj-git.schema/ErrorKind`.
When git ran, the data also has `:args`, `:exit`, `:out` and `:err`.

### Contracts

`clj-git.schema` holds Malli schemas as plain data. Public functions refer to
them in `:malli/schema` metadata. The library does not depend on Malli.
`:clj-git/effect` metadata says what a function does: `:read`, `:write`,
`:destructive`, `:unknown` for `exec`, which runs any git command, or `:none`.
A destructive function can discard work that git cannot easily give back, such
as changes that were not committed, a stash or ignored files. A `:write`
function lists the options that make a call destructive in
`:clj-git/destructive-options`.
This is enough to list the operations with their options, without a registry:

```clojure
(for [[sym v] (ns-publics 'clj-git.core)]
  {:name sym
   :effect (:clj-git/effect (meta v))
   :destructive-options (:clj-git/destructive-options (meta v))
   :doc (:doc (meta v))
   :contract (:malli/schema (meta v))})
```

Decide from `:effect`, not from the name. The common options `:program`, `:env`
and `:cwd` choose what runs on your machine, so a program that takes options
from someone else should not pass these on.

## Known limits

- After `:timeout`, `:parse-failed` or `:remote-unavailable`, an operation with `!`
  can have made its change. Read the state before you try again.
- `diff`, `patch` and `show` replace bytes that are not UTF-8. `show-file` can
  return them as Base64.
- `stage!` with an ignored path in the list stages the other paths, and then throws.
- The numbers of stashes change when another program adds or drops one.
- `clone!` after `:timeout` can leave a part of the directory. When an HTTP server
  sends an empty or one-line answer that is not from git, the result is an empty
  repository and no error.
- `remove-worktree!` also deletes ignored files.
- `config` replaces the credentials that it recognizes with `REDACTED`. It cannot
  recognize a secret under an ordinary name.

## Examples

Programs in `examples` that combine several operations. Each one is a function
that returns data, and also runs from a shell in the directory of clj-git:

- [release_notes.clj](examples/release_notes.clj) groups the commits since the
  last tag: `bb examples/release_notes.clj /work/app`
- [merge_preview.clj](examples/merge_preview.clj) reports the result of a merge
  without changing a branch:
  `bb examples/merge_preview.clj /work/app main feat/x`
- An example with clj-gh, `branch_to_pr.clj`, is in the `examples` of clj-gh.

## More

- [docs/DESIGN.md](docs/DESIGN.md): API conventions
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md): layout and checks
- [JOURNAL.md](JOURNAL.md): development history and remaining work
