(ns clj-git.core
  "Git as data. Each operation takes one options map and returns plain Clojure
  data, or throws an `ex-info` whose data matches `clj-git.schema/ErrorData`.

  Every operation accepts these options:

  - `:cwd` directory to run in (default: the directory of this process)
  - `:env` map of environment variables to add
  - `:program` git executable (default: \"git\")
  - `:timeout-ms` stop git after this long (default: no limit)"
  (:require [clojure.java.io :as io]
            [clj-git.impl.args :as args]
            [clj-git.impl.error :as error]
            [clj-git.impl.parse :as parse]
            [clj-git.impl.process :as process]
            [clj-git.impl.redact :as redact]
            [clj-git.schema :as schema]
            [clojure.string :as str])
  (:import [java.util Arrays Base64]))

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
  {:clj-git/effect :none
   :malli/schema [:=> [:cat :any] [:maybe schema/ErrorData]]}
  [e]
  (let [data (ex-data e)]
    (when (= :clj-git/error (:type data)) data)))

(defn exec
  "Run any git command. This is the low-level escape hatch.

  - `:args` vector of arguments, passed without a shell (required)
  - `:in` text for standard input
  - `:check?` throw when the exit status is not zero (default true)

  Returns `{:args :exit :out :err}`."
  {:clj-git/effect :unknown
   :malli/schema [:=> [:cat schema/ExecOptions] schema/ExecResult]}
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
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/RepositoryOptions] schema/Repository]}
  [opts]
  (error/check-options! :repository schema/RepositoryOptions opts)
  (repository* :repository opts))

(defn discover
  "Like `repository`, but return nil when `:cwd` is not in a repository."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/RepositoryOptions] [:maybe schema/Repository]]}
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
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/StatusOptions] schema/Status]}
  [{:keys [ignored?] :as opts}]
  (error/check-options! :status schema/StatusOptions opts)
  (let [result (apply git :status opts (args/status opts))]
    (cond-> (parsed :status result (parse/status (:out result)))
      ignored? (update :ignored vec))))

(defn- resolve-rev*
  "The object that `rev` names, or nil. The revision goes through standard input,
  so it cannot be read as an option."
  [op opts rev]
  (let [result (process/run-ok op (assoc (common opts)
                                         :args ["cat-file" "--batch-check"]
                                         :in (str rev "\n")))
        object (parsed op result (parse/resolved-rev (:out result)))]
    (when-not (= :missing object) object)))

(defn resolve-rev
  "Find the object that a revision names.

  - `:rev` revision (required)

  Returns `{:oid :type}`. An annotated tag resolves to the tag object. Use
  `\"v1^{commit}\"` for the commit it points to. Throws `:unknown-revision` when
  there is no such object or an abbreviated id is ambiguous."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ResolveRevOptions] schema/ResolvedRev]}
  [{:keys [rev] :as opts}]
  (error/check-options! :resolve-rev schema/ResolveRevOptions opts)
  (or (resolve-rev* :resolve-rev opts rev)
      (throw (error/error :resolve-rev :unknown-revision
                          (str "Unknown revision: " rev) {}))))

(defn- current-branch* [op opts]
  (let [{:keys [exit out]} (process/run-ok
                            op
                            (assoc (common opts)
                                   :args ["symbolic-ref" "--quiet" "HEAD"])
                            ;; Status 1 means that HEAD is not a symbolic ref.
                            #{0 1})
        oid (:oid (resolve-rev* op opts "HEAD^{commit}"))]
    {:name (when (zero? exit) (parse/symbolic-ref out))
     :oid oid
     :detached? (= 1 exit)
     :unborn? (nil? oid)}))

(defn current-branch
  "Describe what HEAD points to.

  Returns `{:name :oid :detached? :unborn?}`. `:name` is nil when HEAD is
  detached. `:oid` is nil when the branch has no commits. These keys have the
  same meaning in the `:branch` of `status`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/CurrentBranchOptions] schema/CurrentBranch]}
  [opts]
  (error/check-options! :current-branch schema/CurrentBranchOptions opts)
  (current-branch* :current-branch opts))

(defn- counts [op opts args n]
  (let [result (apply git op opts args)
        found (parse/counts (:out result))]
    (parsed op result (when (= n (count found)) found))))

(defn count-commits
  "Count the commits that a revision or a range has, as `log` would list them.

  - `:rev` such as `\"HEAD\"` or `\"main..topic\"` (required)

  Returns a number. Throws `:unknown-revision`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/CountCommitsOptions] [:int {:min 0}]]}
  [opts]
  (error/check-options! :count-commits schema/CountCommitsOptions opts)
  (first (counts :count-commits opts (args/count-commits opts) 1)))

(defn ahead-behind
  "Compare two commits by the commits that only one of them has.

  - `:rev` such as a branch (required)
  - `:base` what to compare with, such as `\"origin/main\"` (required)

  Returns `{:ahead :behind}`: the number of commits in `:rev` and not in `:base`,
  and in `:base` and not in `:rev`. Throws `:unknown-revision`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/AheadBehindOptions] schema/AheadBehind]}
  [opts]
  (error/check-options! :ahead-behind schema/AheadBehindOptions opts)
  (let [[ahead behind] (counts :ahead-behind opts (args/ahead-behind opts) 2)]
    {:ahead ahead :behind behind}))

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
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/LogOptions] schema/Log]}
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
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ChangedFilesOptions] schema/ChangedFiles]}
  [opts]
  (diff-result :changed-files schema/ChangedFilesOptions opts
               args/changed-files parse/changed-files))

(defn diff-stat
  "Count changed files and lines. Takes the options of `changed-files`.

  Returns `{:files :additions :deletions}`. Binary files count as files only."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ChangedFilesOptions] schema/DiffStat]}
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
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/DiffOptions] schema/Diff]}
  [opts]
  (diff-result :diff schema/DiffOptions opts args/diff parse/diff))

(defn patch
  "The difference as patch text that `git apply` accepts, with binary changes.
  Takes the options of `changed-files`, and `:context` as in `diff`. Returns an
  empty string when nothing differs."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/DiffOptions] :string]}
  [opts]
  (diff-result :patch schema/DiffOptions opts args/patch identity))

(defn show
  "Read one commit with its changes.

  - `:rev` revision (default: HEAD). An annotated tag gives its commit.
  - `:paths`, `:renames?`, `:context` as in `diff`

  Returns the commit as in `log`, and `:files` as in `diff`. A merge is compared
  with its first parent. Throws `:unknown-revision` when there is no such
  commit."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ShowOptions] schema/Show]}
  [{:keys [rev] :or {rev "HEAD"} :as opts}]
  (error/check-options! :show schema/ShowOptions opts)
  (let [oid (or (:oid (resolve-rev* :show opts (str rev "^{commit}")))
                (throw (error/error :show :unknown-revision
                                    (str "Not a commit: " rev) {})))
        log-result (apply git :show opts (args/log {:rev oid :limit 1}))
        diff-result (apply git :show opts (args/commit-diff oid opts))]
    (assoc (parsed :show log-result (first (parse/log (:out log-result))))
           :files (parsed :show diff-result (parse/diff (:out diff-result))))))

(defn show-file
  "Read the content of a file in a revision.

  - `:rev` revision (required)
  - `:path` path from the top of the tree, whatever `:cwd` is (required)
  - `:encoding` `:utf-8` (default) or `:base64`, for files that are not text

  Returns a string with the stored content. Git does not apply filters or line
  ending conversion. Throws `:unknown-revision`, `:path-not-found` (also for a
  directory or a submodule), or `:not-text` when the content is not valid
  UTF-8."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ShowFileOptions] :string]}
  [{:keys [rev path encoding] :or {encoding :utf-8} :as opts}]
  (error/check-options! :show-file schema/ShowFileOptions opts)
  (let [fail (fn [kind message] (throw (error/error :show-file kind message {})))
        ;; The path can contain a newline, so the names end in NUL.
        found (process/run-ok
               :show-file
               (assoc (common opts)
                      :args ["cat-file" "--batch-check" "-z"]
                      :in (str rev "^{tree}\u0000" rev "^{tree}:" path "\u0000")))
        [tree blob] (parsed :show-file found (parse/tree-and-blob (:out found)))]
    (when-not tree (fail :unknown-revision (str "Unknown revision: " rev)))
    (when-not blob (fail :path-not-found (str "No file " (pr-str path) " in " rev)))
    (let [content (:out (process/run-ok
                         :show-file
                         (assoc (common opts)
                                :args ["cat-file" "blob" blob]
                                :bytes? true)))]
      (if (= :base64 encoding)
        (.encodeToString (Base64/getEncoder) ^bytes content)
        (let [text (String. ^bytes content "UTF-8")]
          ;; Decoding replaces invalid bytes, so they do not encode back.
          (if (Arrays/equals ^bytes content (.getBytes text "UTF-8"))
            text
            (fail :not-text (str "Not UTF-8 text: " (pr-str path)
                                 ". Use :encoding :base64"))))))))

(defn branches
  "List branches by name.

  - `:scope` `:local` (default), `:remote` (remote-tracking branches) or `:all`

  Each branch has `:name`, `:ref`, `:remote?`, `:oid`, `:current?`, `:upstream`,
  `:ahead`, `:behind` and `:worktree` (the directory where it is checked out).
  The counts are nil without an upstream or when the upstream is gone. A branch
  without commits is not listed. See `current-branch`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/BranchesOptions] schema/Branches]}
  [opts]
  (error/check-options! :branches schema/BranchesOptions opts)
  (let [result (apply git :branches opts (args/branches opts))]
    (parsed :branches result (parse/branches (:out result)))))

(defn tags
  "List tags by name.

  Each tag has `:name`, `:ref`, `:oid`, `:annotated?`, `:target`, `:tagger` and
  `:subject`. `:oid` is the object that the ref names. For an annotated tag that
  is the tag object, and `:target` is the `{:oid :type}` it points to. `:tagger`
  and `:subject` are nil for a lightweight tag."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/TagsOptions] schema/Tags]}
  [opts]
  (error/check-options! :tags schema/TagsOptions opts)
  (let [result (apply git :tags opts (args/tags opts))]
    (parsed :tags result (parse/tags (:out result)))))

(defn- worktrees* [op opts]
  (let [result (apply git op opts (args/worktrees opts))]
    (parsed op result (parse/worktrees (:out result)))))

(defn worktrees
  "List the work trees of a repository. The main one is first, and the result is
  the same from all of them.

  Each has `:path`, `:main?`, `:bare?`, `:oid`, `:branch`, `:detached?`,
  `:locked?` and `:prunable?`. `:oid` is nil before the first commit and for a
  bare repository. `:branch` is nil when detached or bare. A locked one has
  `:lock-reason`, which is nil when no reason was given, and a prunable one has
  `:prunable-reason`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/WorktreesOptions] schema/Worktrees]}
  [opts]
  (error/check-options! :worktrees schema/WorktreesOptions opts)
  (worktrees* :worktrees opts))

(defn remotes
  "List the remotes of a repository.

  Each has `:name`, `:fetch-url` (nil when there is none) and `:push-urls`. These
  are the URLs that git uses, after `url.<base>.insteadOf`. Credentials in a URL
  are replaced with `REDACTED`."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/RemotesOptions] schema/Remotes]}
  [opts]
  (error/check-options! :remotes schema/RemotesOptions opts)
  (let [result (apply git :remotes opts (args/remotes opts))
        clean (fn [remote]
                (-> remote
                    (update :fetch-url #(some-> % redact/text))
                    (update :push-urls #(mapv redact/text %))))]
    (mapv clean (parsed :remotes result (parse/remotes (:out result))))))

(defn config
  "Read the git configuration that applies in `:cwd`, from all files.

  - `:key` only entries with this key, such as `\"user.email\"`

  Returns a vector of entries in the order in which git reads them. For a key with
  one value, the last entry applies. Each entry has `:key`, `:value`, `:scope`
  (such as `:local` or `:global`) and `:origin`, as git prints it. `:value` is a
  string as written, or nil for a key without a value, which git reads as true.

  Credentials are replaced with `REDACTED`, and the entry has `:redacted? true`.
  This covers URLs, inline credential helpers, and keys with names such as
  `token`, `password` and `extraheader`. It cannot detect a secret under another
  name."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/ConfigOptions] schema/Config]}
  [{:keys [key] :as opts}]
  (error/check-options! :config schema/ConfigOptions opts)
  (let [result (apply git :config opts (args/config opts))
        entries (parsed :config result (parse/config (:out result)))]
    (into []
          (comp (if key
                  (filter #(= (parse/config-key key) (:key %)))
                  identity)
                (map redact/config-entry))
          entries)))

;; Changes to a repository

(defn init!
  "Create a repository.

  - `:path` directory (required). Git creates it when it does not exist. A
    relative path starts at `:cwd`.
  - `:bare?` without a work tree
  - `:initial-branch` name (default: the user's `init.defaultBranch`)

  Returns the repository as in `repository`, and `:created?`. For an existing
  repository `:created?` is false, and git changes no history or files."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/InitOptions] schema/Init]}
  [{:keys [path cwd] :or {cwd "."} :as opts}]
  (error/check-options! :init! schema/InitOptions opts)
  ;; With an explicit directory, variables such as GIT_DIR do not apply.
  (let [opts (assoc opts :cwd cwd)
        result (apply git :init! opts (args/init opts))
        created? (parsed :init! result (parse/created? (:out result)))
        dir (if (.isAbsolute (io/file path)) path (str (io/file cwd path)))]
    (assoc (repository* :init! (assoc opts :cwd dir)) :created? created?)))

(defn- select! [op opts args]
  (error/check-options! op schema/StageOptions opts)
  (when-let [[path message] (args/selection-problem opts)]
    (error/reject! op path message))
  (apply git op opts (args opts))
  nil)

(defn stage!
  "Copy files from the work tree to the index. This includes deletions.

  - `:paths` files and directories
  - `:all?` true for every change in the work tree, whatever `:cwd` is

  One of them is required. Staging a file with a conflict marks the conflict as
  resolved, also when it still contains conflict markers.

  Returns nil. Throws `:path-not-found`, with nothing staged, or `:path-ignored`.
  In the second case git has staged the other paths."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/StageOptions] :nil]}
  [opts]
  (select! :stage! opts args/stage))

(defn unstage!
  "Set files in the index back to HEAD. Files in the work tree do not change.

  - `:paths` files and directories. One without staged changes is not an error.
  - `:all?` true for the whole index

  One of them is required. For a file with a conflict, git no longer reports the
  conflict. The work tree keeps the conflict markers.

  Returns nil."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/StageOptions] :nil]}
  [opts]
  (select! :unstage! opts args/unstage))

(defn- head-commit [op opts]
  (let [result (apply git op opts (args/log {:rev "HEAD" :limit 1}))]
    (parsed op result (first (parse/log (:out result))))))

(defn commit!
  "Commit the index.

  - `:message` (required, unless `:amend?` is true). Git removes blank lines at
    the start and the end, repeated blank lines, and white space at the end of
    lines.
  - `:amend?` replace the last commit. Without `:message`, its message stays.
  - `:allow-empty?` allow a commit without changes
  - `:paths` commit only these files and directories, as they are in the work
    tree. Other staged changes stay staged and are not in the commit. A path
    must be known to git: stage a new file first. Deletions are included. Git
    does not allow this during a merge or a cherry-pick:
    `:operation-in-progress`.

  Hooks and signing work as configured. Returns the new commit as in `log`.
  Throws `:nothing-to-commit`, `:conflict` when the index has conflicts,
  `:no-identity` when git does not know the author, `:path-not-found` when a
  path is not known to git, or `:command-failed` when a hook stops the commit."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/CommitOptions] schema/Commit]}
  [{:keys [message] :as opts}]
  (error/check-options! :commit! schema/CommitOptions opts)
  (when-let [[path problem] (args/commit-problem opts)]
    (error/reject! :commit! path problem))
  (process/run-ok :commit! (cond-> (assoc (common opts) :args (args/commit opts))
                             message (assoc :in message)))
  (head-commit :commit! opts))

(defn create-branch!
  "Create a branch. HEAD does not move. See `switch!`.

  - `:name` (required)
  - `:from` revision to start at (default: HEAD)
  - `:track?` whether `:from` becomes the upstream (default: the user's
    `branch.autoSetupMerge`, which tracks when `:from` is a remote branch)

  Returns the branch as in `branches`. Throws `:already-exists`. An existing
  branch never changes."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/CreateBranchOptions] schema/Branch]}
  [{:keys [name] :as opts}]
  (error/check-options! :create-branch! schema/CreateBranchOptions opts)
  (apply git :create-branch! opts (args/create-branch opts))
  (let [result (apply git :create-branch! opts (args/branch name))]
    (parsed :create-branch! result (first (parse/branches (:out result))))))

(defn delete-branch!
  "Delete a local branch. Its commits stay in the repository.

  - `:name` (required). `@{-1}` and the like are not allowed.
  - `:force?` delete it also when its commits are not merged. Commits that no
    other branch or tag has can then be lost.

  Without `:force?`, the branch must be merged into its upstream, or into HEAD
  when it has none. Returns nil. Throws `:not-merged`, `:branch-in-use` when a
  work tree has it checked out, or `:unknown-revision` when there is no such
  branch."
  {:clj-git/effect :write
   :clj-git/destructive-options #{:force?}
   :malli/schema [:=> [:cat schema/DeleteBranchOptions] :nil]}
  [opts]
  (error/check-options! :delete-branch! schema/DeleteBranchOptions opts)
  (apply git :delete-branch! opts (args/delete-branch opts))
  nil)

(defn switch!
  "Switch the work tree to another branch or commit.

  - `:branch` existing local branch
  - `:detach` revision. HEAD points to the commit and not to a branch.

  One of them is required. Local changes stay when git can keep them. Throws
  `:would-overwrite` when it cannot, `:unknown-revision`, `:branch-in-use` when
  another work tree has the branch, or `:operation-in-progress` during a merge.
  Nothing changes in these cases. Returns HEAD as in `current-branch`."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/SwitchOptions] schema/CurrentBranch]}
  [opts]
  (error/check-options! :switch! schema/SwitchOptions opts)
  (when-let [[path message] (args/switch-problem opts)]
    (error/reject! :switch! path message))
  (apply git :switch! opts (args/switch opts))
  (current-branch* :switch! opts))

(defn create-tag!
  "Create a tag.

  - `:name` (required)
  - `:rev` what to tag (default: HEAD)
  - `:message` makes an annotated tag. It is signed when the user's configuration
    says so. Without it the tag is lightweight.

  Returns the tag as in `tags`. Throws `:already-exists`. An existing tag never
  changes."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/CreateTagOptions] schema/Tag]}
  [{:keys [name message] :as opts}]
  (error/check-options! :create-tag! schema/CreateTagOptions opts)
  (process/run-ok :create-tag! (cond-> (assoc (common opts)
                                              :args (args/create-tag opts))
                                 message (assoc :in message)))
  (let [result (apply git :create-tag! opts (args/tag name))]
    (parsed :create-tag! result (first (parse/tags (:out result))))))

(defn- merge* [op opts args]
  (let [result (apply git op opts args)]
    {:result (parsed op result (parse/merge-result (:out result)))
     :commit (head-commit op opts)}))

(defn merge!
  "Merge a revision into the current branch.

  - `:rev` (required)
  - `:fast-forward` `:allow`, `:only` or `:never` (default: the user's `merge.ff`,
    or else allow)
  - `:message` for a merge commit (default: git's)

  Returns `:result`, which is `:up-to-date`, `:fast-forward` or `:merged`, and
  `:commit`, which is HEAD afterwards.

  Throws `:conflict` when git cannot merge everything. The merge is then in
  progress: `status` lists the `:conflicted` files. Either resolve them and use
  `stage!` and `commit!`, or use `abort-merge!`. The merge also stays in progress
  when a hook stops the commit, which is `:command-failed`. Throws
  `:not-fast-forward`, `:would-overwrite` or `:unknown-revision` without a change."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/MergeOptions] schema/Merge]}
  [opts]
  (error/check-options! :merge! schema/MergeOptions opts)
  (merge* :merge! opts (args/merge-rev opts)))

(defn abort-merge!
  "End a merge that is in progress, and go back to the state before it. Conflict
  resolutions are lost. Throws when there is no merge. Returns nil."
  {:clj-git/effect :destructive
   :malli/schema [:=> [:cat schema/AbortMergeOptions] :nil]}
  [opts]
  (error/check-options! :abort-merge! schema/AbortMergeOptions opts)
  (git :abort-merge! opts "merge" "--abort")
  nil)

(defn cherry-pick!
  "Apply the changes of one commit to the current branch, as a new commit with
  the same author and message.

  - `:rev` (required)
  - `:mainline` for a merge commit, the number of the parent to compare with
  - `:record-origin?` add the original commit id to the message

  Returns the new commit as in `log`.

  Throws `:conflict` when git cannot apply everything, and `:nothing-to-commit`
  when the branch has these changes already. In both cases the cherry-pick is
  then in progress. Either resolve it and use `stage!` and `commit!`, which keeps
  the original author, or use `abort-cherry-pick!`. Throws `:would-overwrite` or
  `:unknown-revision` without a change."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/CherryPickOptions] schema/Commit]}
  [opts]
  (error/check-options! :cherry-pick! schema/CherryPickOptions opts)
  (apply git :cherry-pick! opts (args/cherry-pick opts))
  (head-commit :cherry-pick! opts))

(defn abort-cherry-pick!
  "End a cherry-pick that is in progress, and go back to the state before it.
  Conflict resolutions are lost. Throws when there is none. Returns nil."
  {:clj-git/effect :destructive
   :malli/schema [:=> [:cat schema/AbortCherryPickOptions] :nil]}
  [opts]
  (error/check-options! :abort-cherry-pick! schema/AbortCherryPickOptions opts)
  (git :abort-cherry-pick! opts "cherry-pick" "--abort")
  nil)

(defn- stashes* [op opts]
  (let [result (apply git op opts (args/stashes opts))]
    (parsed op result (parse/stashes (:out result)))))

(defn stashes
  "List the stashes, newest first.

  Each has `:index`, `:oid`, `:subject` and `:date`. Git puts the branch in the
  subject, as in `\"On main: message\"`. All work trees share the stashes."
  {:clj-git/effect :read
   :malli/schema [:=> [:cat schema/StashesOptions] schema/Stashes]}
  [opts]
  (error/check-options! :stashes schema/StashesOptions opts)
  (stashes* :stashes opts))

(defn stash!
  "Save local changes as a stash, and remove them from the work tree and the
  index.

  - `:message`
  - `:untracked?` include untracked files (default: false, they stay)
  - `:keep-index?` leave staged changes in place. The stash contains them too.
  - `:paths` only these files and directories

  Returns the stash as in `stashes`, or nil when there was nothing to save."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/StashOptions] [:maybe schema/Stash]]}
  [opts]
  (error/check-options! :stash! schema/StashOptions opts)
  (let [result (apply git :stash! opts (args/stash opts))]
    (when-not (= "No local changes to save\n" (:out result))
      (parsed :stash! result (first (stashes* :stash! opts))))))

(defn- use-stash! [op command opts]
  (error/check-options! op schema/StashApplyOptions opts)
  (apply git op opts (args/stash-apply command opts))
  nil)

(defn stash-apply!
  "Apply a stash to the work tree, and keep the stash.

  - `:index` number of the stash (default: 0, the newest)
  - `:staged?` also restore what was staged (default: false, changes to tracked
    files come back unstaged)

  Returns nil. Throws `:conflict`, with conflict markers in the work tree;
  `:would-overwrite`; or `:unknown-revision` when there is no such stash. When an
  untracked file is in the way, git can restore the other files first."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/StashApplyOptions] :nil]}
  [opts]
  (use-stash! :stash-apply! "apply" opts))

(defn stash-pop!
  "Apply a stash as `stash-apply!` does, and then remove it. Git keeps the stash
  after an error. Without `:staged?`, a file that was staged in a different
  version than in the work tree comes back in the work tree version only."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/StashApplyOptions] :nil]}
  [opts]
  (use-stash! :stash-pop! "pop" opts))

(defn stash-drop!
  "Remove a stash without applying it. Its changes are lost.

  - `:index` number of the stash (required)

  Returns nil."
  {:clj-git/effect :destructive
   :malli/schema [:=> [:cat schema/StashDropOptions] :nil]}
  [{:keys [index] :as opts}]
  (error/check-options! :stash-drop! schema/StashDropOptions opts)
  (git :stash-drop! opts "stash" "drop" "--quiet" (str index))
  nil)

;; Remotes. ssh can ask a question on a terminal. `:timeout-ms` limits the wait.

(defn clone!
  "Copy a repository into a new directory.

  - `:url` URL or path of the repository (required)
  - `:path` directory for the copy (required). It can exist when it is empty.
  - `:branch` branch or tag to check out (default: the remote's HEAD)
  - `:depth` number of commits of history. Git ignores it for a local path, but
    not for a `file://` URL.
  - `:bare?` without a work tree

  Relative paths start at `:cwd`. Submodules are not cloned. Returns the new
  repository as in `repository`. Git removes the directory after an error, but
  not after `:timeout`."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/CloneOptions] schema/Repository]}
  [{:keys [path cwd] :or {cwd "."} :as opts}]
  (error/check-options! :clone! schema/CloneOptions opts)
  ;; With an explicit directory, variables such as GIT_DIR do not apply.
  (let [opts (assoc opts :cwd cwd)]
    (apply git :clone! opts (args/clone opts))
    (repository* :clone! (assoc opts :cwd (if (.isAbsolute (io/file path))
                                            path
                                            (str (io/file cwd path)))))))

(defn- update-refs!
  "Run a command that reports one result for each ref. Git updates the other refs
  when it rejects one, so the error data has all results in `:updates`."
  [op opts args parse kind]
  (let [{:keys [out exit] :as result} (process/run op (assoc (common opts) :args args))
        updates (parse out)
        rejected (filter #(= :rejected (:result %)) updates)]
    (cond
      (seq rejected)
      (throw (error/error op (kind rejected)
                          (str "Rejected: "
                               (str/join ", " (map (fn [{:keys [ref to reason]}]
                                                     (cond-> (or ref to)
                                                       reason (str " (" reason ")")))
                                                   rejected)))
                          (cond-> (assoc result :updates updates)
                            (:cwd opts) (assoc :cwd (:cwd opts)))))

      (not (zero? exit))
      (throw (error/command-error
              op (cond-> result (:cwd opts) (assoc :cwd (:cwd opts)))))

      :else (parsed op result updates))))

(defn fetch!
  "Get commits and refs from a remote. Local branches and the work tree do not
  change, unless a refspec names a local branch.

  - `:remote` name of a remote, or a URL (required)
  - `:refspecs` such as `[\"main\"]` (default: the configured ones). The form
    that forces, `+main:mine`, is not allowed.
  - `:prune?` remove remote-tracking branches that do not exist on the remote
    (default: the user's `fetch.prune`, or else false). Tags always stay.

  Returns the changed refs, each with `:ref`, `:result`, `:old-oid` and
  `:new-oid`. Empty means that nothing changed. A refspec without a destination,
  such as `\"refs/pull/1/head\"`, gives an item for `\"FETCH_HEAD\"` with the
  commit in `:new-oid`, each time. Submodules are not fetched.

  Throws `:rejected` when git refuses to change a local ref. `:updates` in the
  error data has the result for every ref. Also throws `:remote-not-found`,
  `:remote-unavailable`, `:access-denied`, or `:unknown-revision` when the remote
  does not have a ref."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/FetchOptions] schema/Fetched]}
  [opts]
  (error/check-options! :fetch! schema/FetchOptions opts)
  (update-refs! :fetch! opts (args/fetch opts) parse/fetched (constantly :rejected)))

(defn- push-kind [rejected]
  (if (every? #(contains? #{"fetch first" "non-fast-forward"} (:reason %)) rejected)
    :not-fast-forward
    :rejected))

(defn push!
  "Send branches or tags to a remote.

  - `:remote` name of a remote, or a URL (required)
  - `:refspecs` what to push (required), such as `[\"main\"]`, `[\"refs/tags/v1\"]`
    or `[\"local:remote\"]`. The forms that force or delete are not allowed. When
    a branch and a tag can have the same name, use `\"refs/heads/main\"`.
  - `:set-upstream?` make the remote branches the upstreams (default: false)
  - `:force-with-lease` map from a branch of the remote to the full id of the
    commit that you expect there. Replaces that branch only when it still has
    this commit.

  Returns a map for each ref with `:from`, `:to` and `:result`. Tags are only
  pushed when a refspec names them.

  Throws `:not-fast-forward` when the remote has other commits, and `:rejected`
  for other refusals, such as a hook or a lease. Other refs can be pushed
  then: `:updates` in the error data has the result for every ref, with
  `:reason`. After `:timeout` or `:remote-unavailable` the push can be complete.
  Use `fetch!` before another attempt."
  {:clj-git/effect :write
   :clj-git/destructive-options #{:force-with-lease}
   :malli/schema [:=> [:cat schema/PushOptions] schema/Pushed]}
  [opts]
  (error/check-options! :push! schema/PushOptions opts)
  (update-refs! :push! opts (args/push opts) parse/pushed push-kind))

(defn pull!
  "Fetch one branch from a remote and merge it into the current branch.

  - `:remote` name of a remote, or a URL (required)
  - `:branch` branch of the remote (required)
  - `:fast-forward` as in `merge!`, but the default is `:only`. Then this throws
    `:not-fast-forward` when both sides have new commits.

  Returns `:result` and `:commit` as `merge!` does. Never rebases, whatever
  `pull.rebase` says. Throws the errors of `fetch!` and `merge!`. The fetched
  commits stay after an error in the merge, and a conflict leaves the merge in
  progress."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/PullOptions] schema/Merge]}
  [opts]
  (error/check-options! :pull! schema/PullOptions opts)
  (merge* :pull! opts (args/pull opts)))

;; Work trees

(defn add-worktree!
  "Create a linked work tree in a new directory.

  - `:path` the directory (required). A relative path starts at `:cwd`.
  - `:branch` existing local branch to check out
  - `:new-branch` branch to create, at `:from` (default: HEAD)
  - `:detach` revision to check out without a branch

  One of the last three is required. Returns the work tree as in `worktrees`.
  Throws `:already-exists` for the directory or the new branch, `:branch-in-use`
  when another work tree has the branch, or `:unknown-revision`."
  {:clj-git/effect :write
   :malli/schema [:=> [:cat schema/AddWorktreeOptions] schema/Worktree]}
  [{:keys [path branch cwd] :or {cwd "."} :as opts}]
  (error/check-options! :add-worktree! schema/AddWorktreeOptions opts)
  (when-let [[path message] (args/add-worktree-problem opts)]
    (error/reject! :add-worktree! path message))
  ;; For a name that only a remote has, git would create a local branch.
  (when (and branch (nil? (resolve-rev* :add-worktree! opts (str "refs/heads/" branch))))
    (throw (error/error :add-worktree! :unknown-revision
                        (str "No local branch: " branch) {})))
  (let [result (apply git :add-worktree! opts (args/add-worktree opts))
        file (io/file path)
        dir (.getCanonicalPath (if (.isAbsolute file) file (io/file cwd path)))]
    (parsed :add-worktree! result
            (some #(when (= dir (.getCanonicalPath (io/file (:path %)))) %)
                  (worktrees* :add-worktree! opts)))))

(defn remove-worktree!
  "Remove a linked work tree and its directory. Its branch stays.

  - `:path` the directory (required). A relative path starts at `:cwd`.

  Files that git ignores are deleted with the directory. Throws
  `:would-overwrite` when there are changes or untracked files, `:locked` for a
  locked work tree, and `:path-not-found` when this is not a work tree of the
  repository. Nothing is removed in these cases. Returns nil."
  {:clj-git/effect :destructive
   :malli/schema [:=> [:cat schema/RemoveWorktreeOptions] :nil]}
  [opts]
  (error/check-options! :remove-worktree! schema/RemoveWorktreeOptions opts)
  (apply git :remove-worktree! opts (args/remove-worktree opts))
  nil)
