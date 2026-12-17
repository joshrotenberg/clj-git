(ns clj-git.core
  "Git as data. Each operation takes one options map and returns plain Clojure
  data, or throws an `ex-info` whose data matches `clj-git.schema/ErrorData`.

  Every operation accepts these options:

  - `:cwd` directory to run in (default: the directory of this process)
  - `:env` map of environment variables to add
  - `:program` git executable (default: \"git\")
  - `:timeout-ms` stop git after this long (default: no limit)"
  (:require [clj-git.impl.args :as args]
            [clj-git.impl.error :as error]
            [clj-git.impl.parse :as parse]
            [clj-git.impl.process :as process]
            [clj-git.schema :as schema]))

(defn- common [opts]
  (select-keys opts [:cwd :env :program :timeout-ms]))

(defn- git [op opts & args]
  (process/run-ok op (assoc (common opts) :args (vec args))))

(defn- parsed [op result value]
  (if (some? value)
    value
    (throw (error/error op :parse-failed "Unexpected output from git" result))))

(defn error-data
  "The structured data of an exception thrown by this library, or nil for any
  other exception."
  [e]
  (let [data (ex-data e)]
    (when (= :clj-git/error (:type data)) data)))

(defn exec
  "Run any git command. This is the low-level escape hatch.

  - `:args` vector of arguments, passed without a shell (required)
  - `:in` text for standard input
  - `:check?` throw when the exit status is not zero (default true)

  Returns `{:args :exit :out :err}`."
  {:malli/schema [:=> [:cat schema/ExecOptions] schema/ExecResult]}
  [opts]
  (error/check-options! :exec schema/ExecOptions opts)
  (let [run (if (:check? opts true) process/run-ok process/run)]
    (run :exec (assoc (common opts) :args (:args opts) :in (:in opts)))))

(defn- repository* [op opts]
  (let [result (git op opts "rev-parse" "--path-format=absolute"
                    "--git-dir" "--git-common-dir" "--is-bare-repository"
                    "--is-inside-work-tree" "--show-object-format")
        repo (parsed op result (parse/repository (:out result)))
        root (when (:inside-work-tree? repo)
               (parse/chomp (:out (git op opts "rev-parse"
                                       "--path-format=absolute"
                                       "--show-toplevel"))))]
    (-> repo
        (dissoc :inside-work-tree?)
        (assoc :root root))))

(defn repository
  "Describe the repository that contains `:cwd`.

  Returns a map:

  - `:root` top directory of the work tree, or nil when `:cwd` is not in one
    (a bare repository or a git directory)
  - `:git-dir` git directory of this work tree
  - `:common-dir` git directory shared by all work trees
  - `:bare?`, `:linked-worktree?`
  - `:object-format` `:sha1` or `:sha256`

  Throws `:not-a-repository` outside a repository. See `discover`."
  {:malli/schema [:=> [:cat schema/RepositoryOptions] schema/Repository]}
  [opts]
  (error/check-options! :repository schema/RepositoryOptions opts)
  (repository* :repository opts))

(defn discover
  "Like `repository`, but return nil when `:cwd` is not in a repository."
  {:malli/schema [:=> [:cat schema/RepositoryOptions] [:maybe schema/Repository]]}
  [opts]
  (error/check-options! :discover schema/RepositoryOptions opts)
  (try
    (repository* :discover opts)
    (catch clojure.lang.ExceptionInfo e
      (when-not (= :not-a-repository (:kind (error-data e)))
        (throw e)))))

(defn status
  "Describe the branch and the changes in the work tree.

  - `:paths` vector of paths to report on (default: the whole work tree)
  - `:untracked` `:no`, `:normal` (a directory of untracked files is one entry
    that ends in `/`) or `:all` (default: git's `status.showUntrackedFiles`
    setting, which is `:normal` unless configured)
  - `:ignored?` also report ignored files
  - `:renames?` detect renames (default true)

  Returns a map:

  - `:branch` with `:name` (nil when detached), `:oid` (nil when unborn),
    `:detached?`, `:unborn?`, `:upstream`, `:ahead` and `:behind`. The counts
    are nil without an upstream or when the upstream branch is gone.
  - `:staged` changes in the index, `:unstaged` changes in the work tree. A file
    can be in both.
  - `:untracked`, `:conflicted`, and with `:ignored?` also `:ignored`
  - `:clean?` true when there are no changes, conflicts or untracked files among
    the files reported

  Each entry has `:path` and `:status`. Renamed and copied entries also have
  `:orig-path` and `:similarity`."
  {:malli/schema [:=> [:cat schema/StatusOptions] schema/Status]}
  [{:keys [ignored?] :as opts}]
  (error/check-options! :status schema/StatusOptions opts)
  (let [result (apply git :status opts (args/status opts))]
    (cond-> (parsed :status result (parse/status (:out result)))
      ignored? (update :ignored vec))))

(defn- resolve-rev*
  "The object that `rev` names, or nil. The revision goes through standard input,
  so it cannot be read as an option."
  [op opts rev]
  (parse/resolved-rev
   (:out (process/run-ok op (assoc (common opts)
                                   :args ["cat-file" "--batch-check"]
                                   :in (str rev "\n"))))))

(defn resolve-rev
  "Find the object that a revision names.

  - `:rev` revision (required)

  Returns `{:oid :type}`. An annotated tag resolves to the tag object. Use
  `\"v1^{commit}\"` for the commit it points to. Throws `:unknown-revision` when
  there is no such object or an abbreviated id is ambiguous."
  {:malli/schema [:=> [:cat schema/ResolveRevOptions] schema/ResolvedRev]}
  [{:keys [rev] :as opts}]
  (error/check-options! :resolve-rev schema/ResolveRevOptions opts)
  (or (resolve-rev* :resolve-rev opts rev)
      (throw (error/error :resolve-rev :unknown-revision
                          (str "Unknown revision: " rev) {}))))

(defn current-branch
  "Describe what HEAD points to.

  Returns `{:name :oid :detached? :unborn?}`. `:name` is nil when HEAD is
  detached. `:oid` is nil when the branch has no commits. These keys have the
  same meaning in the `:branch` of `status`."
  {:malli/schema [:=> [:cat schema/CurrentBranchOptions] schema/CurrentBranch]}
  [opts]
  (error/check-options! :current-branch schema/CurrentBranchOptions opts)
  (let [{:keys [exit out]} (process/run-ok
                            :current-branch
                            (assoc (common opts)
                                   :args ["symbolic-ref" "--quiet" "HEAD"])
                            ;; Status 1 means that HEAD is not a symbolic ref.
                            #{0 1})
        oid (:oid (resolve-rev* :current-branch opts "HEAD^{commit}"))]
    {:name (when (zero? exit) (parse/symbolic-ref out))
     :oid oid
     :detached? (= 1 exit)
     :unborn? (nil? oid)}))

(defn log
  "List commits, newest first.

  - `:rev` revision or range such as `\"main..topic\"` (default: HEAD)
  - `:all?` start from every ref
  - `:limit`, `:skip` numbers of commits. There is no default limit.
  - `:paths` only commits that change these paths
  - `:follow?` follow a single path through renames and copies
  - `:first-parent?` follow only the first parent of merges
  - `:merges` `:only` or `:none`
  - `:since`, `:until` dates in any form that git accepts. Git does not reject
    text that it cannot read as a date, so prefer ISO 8601.
  - `:author`, `:grep` regular expressions for the author and the message

  Returns a vector of commits with `:oid`, `:tree`, `:parents`, `:author`,
  `:committer`, `:subject` and `:message` (the whole message). The vector is
  empty when the current branch has no commits."
  {:malli/schema [:=> [:cat schema/LogOptions] schema/Log]}
  [opts]
  (error/check-options! :log schema/LogOptions opts)
  (try
    (let [result (apply git :log opts (args/log opts))]
      (parsed :log result (parse/log (:out result))))
    (catch clojure.lang.ExceptionInfo e
      (if (= :no-commits (:kind (error-data e)))
        []
        (throw e)))))

(defn- diff-result [op schema opts args parse]
  (error/check-options! op schema opts)
  (when-let [[path message] (args/diff-problem opts)]
    (error/reject! op path message))
  (let [result (apply git op opts (args opts))]
    (parsed op result (parse (:out result)))))

(defn changed-files
  "List the files that differ between two states.

  The options choose what to compare:

  | Options | Compares |
  |---|---|
  | none | the index with the work tree |
  | `:staged? true` | HEAD, or `:from`, with the index |
  | `:from` | a revision with the work tree |
  | `:from` and `:to` | two revisions |

  - `:merge-base?` start from the merge base of `:from` and the other side
  - `:paths` only these paths
  - `:renames?` detect renames (default true)

  Returns a vector of maps with `:path`, `:status`, `:old-mode`, `:new-mode`,
  `:binary?`, `:additions` and `:deletions`. Renamed and copied files also have
  `:orig-path` and `:similarity`. Counts are nil for binary files. A conflicted
  file has the status `:unmerged`. Untracked files are not part of a diff. See
  `status`."
  {:malli/schema [:=> [:cat schema/ChangedFilesOptions] schema/ChangedFiles]}
  [opts]
  (diff-result :changed-files schema/ChangedFilesOptions opts
               args/changed-files parse/changed-files))

(defn diff-stat
  "Count changed files and lines. Takes the options of `changed-files`.

  Returns `{:files :additions :deletions}`. Binary files count as files only."
  {:malli/schema [:=> [:cat schema/ChangedFilesOptions] schema/DiffStat]}
  [opts]
  (parse/diff-stat (diff-result :diff-stat schema/ChangedFilesOptions opts
                                args/changed-files parse/changed-files)))

(defn diff
  "Like `changed-files`, with the changed lines of each file.

  - `:context` number of unchanged lines around a change (default 3)

  Each file also has `:hunks`. A hunk has `:old-start`, `:old-lines`,
  `:new-start`, `:new-lines`, `:section` (text that git found to locate it) and
  `:lines`, a vector of `[kind text]` where kind is `:context`, `:added` or
  `:deleted`. `:old-no-newline?` and `:new-no-newline?` tell that the file ends
  there without a newline. Binary and conflicted files have no hunks."
  {:malli/schema [:=> [:cat schema/DiffOptions] schema/Diff]}
  [opts]
  (diff-result :diff schema/DiffOptions opts args/diff parse/diff))

(defn patch
  "The difference as patch text that `git apply` accepts, with binary changes.
  Takes the options of `diff`. Returns an empty string when nothing differs."
  {:malli/schema [:=> [:cat schema/DiffOptions] :string]}
  [opts]
  (diff-result :patch schema/DiffOptions opts args/patch identity))
