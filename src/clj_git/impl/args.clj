(ns clj-git.impl.args
  "Pure functions from options to git argument vectors."
  (:require [clojure.string :as str]))

(defn pathspecs
  "Arguments that limit a command to `paths`.

  Each path is literal. A relative path starts at the top of the work tree,
  whatever the current directory is. An absolute path must be inside it."
  [paths]
  (when (seq paths)
    (into ["--"]
          (map #(str (if (str/starts-with? % "/") ":(literal)" ":(top,literal)") %))
          paths)))

(def ^:private commit-format
  (str/join "%x00" ["%H" "%T" "%P" "%an" "%ae" "%aI" "%cn" "%ce" "%cI" "%s" "%B"]))

(defn log
  [{:keys [rev all? limit skip paths follow? first-parent? merges since until
           author grep]}]
  (-> ["log" "-z" (str "--format=tformat:" commit-format) "--encoding=UTF-8"
       "--no-show-signature" (if follow? "--follow" "--no-follow")]
      (cond->
       all? (conj "--all")
       limit (conj (str "--max-count=" limit))
       skip (conj (str "--skip=" skip))
       first-parent? (conj "--first-parent")
       (= :only merges) (conj "--merges")
       (= :none merges) (conj "--no-merges")
       since (conj (str "--since=" since))
       until (conj (str "--until=" until))
       author (conj (str "--author=" author))
       grep (conj (str "--grep=" grep))
       rev (conj rev))
      ;; The separator also tells git that `rev` is not a path.
      (into (or (pathspecs paths) ["--"]))))

(defn status [{:keys [untracked ignored? renames? paths] :or {renames? true}}]
  (-> ["--no-optional-locks" "status" "--porcelain=v2" "-z" "--branch"
       (if renames? "--find-renames" "--no-renames")]
      (cond->
       untracked (conj (str "--untracked-files=" (name untracked)))
       ignored? (conj "--ignored"))
      (into (pathspecs paths))))

(defn diff-problem
  "Why a combination of diff options has no meaning, as [path message], or nil."
  [{:keys [staged? from to merge-base?]}]
  (cond
    (and to (not from)) [[:to] "needs :from"]
    (and to staged?) [[:to] "cannot be combined with :staged?"]
    (and merge-base? (not from)) [[:merge-base?] "needs :from"]))

(defn- diff-form
  "Flags for every setting that changes the form of a diff."
  [{:keys [renames?] :or {renames? true}}]
  ["--no-color" "--no-ext-diff" "--no-textconv" "--no-relative"
   "--default-prefix" "--submodule=short" "--inter-hunk-context=0"
   (if renames? "--find-renames" "--no-renames")])

(defn- diff-command
  "A `git diff` command with `output` flags."
  [output {:keys [staged? from to merge-base? paths] :as opts}]
  (-> ["--no-optional-locks" "diff"]
      (into output)
      (into (diff-form opts))
      (cond->
       staged? (conj "--cached")
       merge-base? (conj "--merge-base")
       ;; Report a conflicted file as unmerged. Git's default here is a combined
       ;; diff, which has another format. The flag is only valid without revisions.
       (not (or staged? from)) (conj "-0")
       from (conj from)
       to (conj to))
      (into (or (pathspecs paths) ["--"]))))

(defn changed-files [opts]
  (diff-command ["-z" "--raw" "--numstat"] opts))

(defn- unified [{:keys [context] :or {context 3}}]
  (str "--unified=" context))

(defn diff [opts]
  (diff-command ["-z" "--raw" "--numstat" "--patch" (unified opts)] opts))

(defn patch [opts]
  (diff-command ["--patch" "--binary" "--full-index" (unified opts)] opts))

(defn commit-diff
  "The changes of the commit `oid`. A merge is compared with its first parent and
  a root commit with nothing."
  [oid {:keys [paths] :as opts}]
  (-> ["diff-tree" "-r" "--root" "--no-commit-id" "--diff-merges=first-parent"
       "-z" "--raw" "--numstat" "--patch" (unified opts)]
      (into (diff-form opts))
      (conj oid)
      (into (or (pathspecs paths) ["--"]))))

(defn- ref-format
  "A `for-each-ref` format in which every field ends in NUL."
  [fields]
  (str "--format=" (str/join (map #(str "%(" % ")%00") fields))))

(defn- branch-refs [patterns]
  (into ["for-each-ref"
         (ref-format ["refname" "objectname" "HEAD" "upstream" "upstream:track"
                      "symref" "worktreepath"])]
        patterns))

(defn branch [name]
  (branch-refs [(str "refs/heads/" name)]))

(defn branches [{:keys [scope] :or {scope :local}}]
  (branch-refs
   ({:local ["refs/heads"]
     :remote ["refs/remotes"]
     :all ["refs/heads" "refs/remotes"]} scope)))

(defn- tag-refs [pattern]
  ["for-each-ref"
   (ref-format ["refname" "objectname" "objecttype" "*objectname" "*objecttype"
                "taggername" "taggeremail:trim" "taggerdate:iso-strict"
                "contents:subject"])
   pattern])

(defn tag [name]
  (tag-refs (str "refs/tags/" name)))

(defn tags [_]
  (tag-refs "refs/tags"))

(defn worktrees [_]
  ["worktree" "list" "--porcelain" "-z"])

(defn remotes [_]
  ["remote" "--verbose"])

(defn config [_]
  ["config" "--null" "--show-scope" "--show-origin" "--list"])

(defn init [{:keys [path bare? initial-branch]}]
  (-> ["init"]
      (cond->
       bare? (conj "--bare")
       initial-branch (conj (str "--initial-branch=" initial-branch)))
      (conj "--" path)))

(defn selection-problem
  "Why `:paths` and `:all?` do not select anything, as [path message], or nil."
  [{:keys [paths all?]}]
  (cond
    (and paths all?) [[:all?] "cannot be combined with :paths"]
    (not (or paths all?)) [[:paths] "is required, unless :all? is true"]))

(defn stage [{:keys [paths]}]
  (into ["add" "--all"] (pathspecs paths)))

(defn unstage
  "The pathspec is always present. Without one, `git reset` would also end a
  merge."
  [{:keys [paths]}]
  (into ["reset" "--quiet"] (or (pathspecs paths) ["--" ":(top)"])))

(defn commit-problem [{:keys [message amend?]}]
  (when-not (or message amend?)
    [[:message] "is required, unless :amend? is true"]))

(defn commit
  "The message goes to standard input. The flags replace user configuration that
  would change or mislabel it."
  [{:keys [message amend? allow-empty? paths]}]
  (cond-> ["-c" "i18n.commitEncoding=UTF-8" "commit" "--quiet"]
    amend? (conj "--amend")
    allow-empty? (conj "--allow-empty")
    message (conj "--cleanup=whitespace" "--file=-")
    (not message) (conj "--no-edit")
    paths (-> (conj "--only") (into (pathspecs paths)))))

(defn create-branch [{:keys [name from track?] :or {from "HEAD"}}]
  (-> ["branch"]
      (cond-> (some? track?) (conj (if track? "--track" "--no-track")))
      (conj "--" name from)))

(defn delete-branch
  "`--end-of-options` makes git read the name as a name. The schema also rejects a
  leading dash."
  [{:keys [name force?]}]
  ["branch" (if force? "-D" "-d") "--end-of-options" name])

(defn count-commits [{:keys [rev]}]
  ["rev-list" "--count" rev "--"])

(defn ahead-behind
  "The left side of `A...B` is the branch, the right side is the base."
  [{:keys [rev base]}]
  ["rev-list" "--left-right" "--count" (str rev "..." base) "--"])

(defn switch-problem
  "Why the options do not name one target, as [path message], or nil."
  [{:keys [branch detach]}]
  (cond
    (and branch detach) [[:detach] "cannot be combined with :branch"]
    (not (or branch detach)) [[:branch] "is required, unless :detach is given"]))

(defn switch
  "Without `--no-guess`, git can create a branch from a remote one."
  [{:keys [branch detach]}]
  (if branch
    ["switch" "--quiet" "--no-guess" branch]
    ["switch" "--quiet" "--detach" detach]))

(defn create-tag
  "Without a message the tag is never signed, because git would open an editor."
  [{:keys [name rev message] :or {rev "HEAD"}}]
  (-> ["tag"]
      (into (if message
              ["--annotate" "--cleanup=whitespace" "--file=-"]
              ["--no-sign"]))
      (conj "--" name rev)))

(defn merge-rev [{:keys [rev fast-forward message]}]
  (-> ["-c" "i18n.commitEncoding=UTF-8" "merge" "--no-stat" "--no-edit" "--commit"
       "--no-squash"]
      (cond->
       fast-forward (conj ({:allow "--ff" :only "--ff-only" :never "--no-ff"}
                           fast-forward))
       message (conj "--cleanup=whitespace" "--no-log" (str "-m" message)))
      (conj rev)))

(defn cherry-pick [{:keys [rev mainline record-origin?]}]
  (-> ["-c" "i18n.commitEncoding=UTF-8" "cherry-pick"]
      (cond->
       mainline (conj (str "--mainline=" mainline))
       record-origin? (conj "-x"))
      (conj rev)))

(defn stash [{:keys [message untracked? keep-index? paths]}]
  (-> ["-c" "i18n.commitEncoding=UTF-8" "stash" "push"
       (if keep-index? "--keep-index" "--no-keep-index")]
      (cond->
       untracked? (conj "--include-untracked")
       message (conj (str "--message=" message)))
      (into (pathspecs paths))))

(defn stashes [_]
  ["stash" "list" "-z" "--no-show-signature" "--encoding=UTF-8"
   "--format=tformat:%H%x00%gs%x00%cI"])

(defn stash-apply [command {:keys [index staged?] :or {index 0}}]
  ["stash" command (if staged? "--index" "--no-index") (str index)])

(defn clone [{:keys [url path branch depth bare?]}]
  (-> ["clone" "--no-recurse-submodules"]
      (cond->
       branch (conj (str "--branch=" branch))
       depth (conj (str "--depth=" depth))
       bare? (conj "--bare"))
      (conj "--" url path)))

(defn fetch
  "Without `--show-forced-updates`, `fetch.showForcedUpdates` can make git replace a
  local branch that has other commits. Without `--no-prune-tags`,
  `fetch.pruneTags` can make it delete local tags."
  [{:keys [remote refspecs prune?]}]
  (-> ["fetch" "--porcelain" "--no-recurse-submodules" "--show-forced-updates"
       "--no-prune-tags"]
      (cond->
       (some? prune?) (conj (if prune? "--prune" "--no-prune")))
      (conj "--" remote)
      (into refspecs)))

(defn push [{:keys [remote refspecs set-upstream? force-with-lease]}]
  (-> ["push" "--porcelain" "--no-follow-tags"]
      (cond-> set-upstream? (conj "--set-upstream"))
      (into (map (fn [[ref oid]] (str "--force-with-lease=" ref ":" oid)))
            (sort force-with-lease))
      (conj "--" remote)
      (into refspecs)))

(defn pull
  "`--no-rebase` is first, because `pull.rebase` can change what a pull does."
  [{:keys [remote branch fast-forward] :or {fast-forward :only}}]
  ["-c" "i18n.commitEncoding=UTF-8" "pull" "--no-rebase" "--no-stat" "--no-edit"
   "--commit" "--no-squash" "--no-recurse-submodules"
   ({:allow "--ff" :only "--ff-only" :never "--no-ff"} fast-forward)
   "--" remote branch])

(defn add-worktree-problem
  "Why the options do not name one thing to check out, as [path message], or nil."
  [{:keys [from new-branch] :as opts}]
  (let [given (filterv #(contains? opts %) [:branch :new-branch :detach])]
    (cond
      (empty? given) [[] "needs :branch, :new-branch or :detach"]
      (next given) [[(second given)] (str "cannot be combined with " (first given))]
      (and from (not new-branch)) [[:from] "needs :new-branch"])))

(defn add-worktree [{:keys [path branch new-branch from detach] :or {from "HEAD"}}]
  (into ["worktree" "add"]
        (cond
          new-branch ["-b" new-branch "--" path from]
          detach ["--detach" "--" path detach]
          :else ["--" path branch])))

(defn remove-worktree [{:keys [path]}]
  ["worktree" "remove" "--" path])
