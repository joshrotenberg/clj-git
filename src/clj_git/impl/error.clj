(ns clj-git.impl.error
  "Builds structured errors and classifies git failures."
  (:require [clojure.string :as str]
            [clj-git.impl.check :as check]
            [clj-git.impl.redact :as redact]))

(defn- clean [data]
  (cond-> data
    (:args data) (update :args #(mapv redact/text %))
    (:out data) (update :out redact/text)
    (:err data) (update :err redact/text)))

(defn error
  "An exception with the data described by `clj-git.schema/ErrorData`."
  ([op kind message data] (error op kind message data nil))
  ([op kind message data cause]
   (let [message (redact/text message)]
     (ex-info message
              (merge (clean data)
                     {:type :clj-git/error :kind kind :op op :message message})
              cause))))

(def ^:private patterns
  ;; Matched in order against stderr. Git runs with LANGUAGE=C, so the text is
  ;; not translated.
  [[#"not a git repository" :not-a-repository]
   [#"must be run in a work tree" :no-work-tree]
   [#"detected dubious ownership" :unsafe-repository]
   [#"\.lock': File exists" :locked]
   [#"(?m)^(?:fatal|error): pathspec [\s\S]* did not match any file" :path-not-found]
   [#"(?m)^The following paths are ignored by" :path-ignored]
   [#"because you have unmerged files|(?m)^error: could not apply " :conflict]
   [#"previous cherry-pick is now empty" :nothing-to-commit]
   [#"You do not have the initial commit yet" :no-commits]
   [#"only has \d+ entr|No stash entries found|is not a valid reference" :unknown-revision]
   [#"(?m)^fatal: (?:a branch named|tag) '.*' already exists" :already-exists]
   [#"is already (?:used by worktree|checked out) at|(?i)cannot delete branch '.*' (?:used by worktree|checked out) at" :branch-in-use]
   [#"(?mi)^error: (?:the )?branch '.*' is not fully merged" :not-merged]
   [#"cannot do a partial commit during" :operation-in-progress]
   [#"(?m)^error: branch '.*' not found" :unknown-revision]
   [#"would be (?:overwritten|removed) by|could not restore untracked files" :would-overwrite]
   [#"Not possible to fast-forward" :not-fast-forward]
   [#"cannot switch branch while|You have not concluded your" :operation-in-progress]
   [#"(?m)^(?:Author|Committer) identity unknown|empty ident name" :no-identity]
   [#"does not appear to be a git repository|info/refs not valid: is this a git repository|(?mi)^(?:fatal|error|remote): repository .*(?:does not exist|not found)" :remote-not-found]
   [#"Authentication failed|could not read (?:Username|Password)|Permission denied \(|Host key verification failed|returned error: 40[13]" :access-denied]
   [#"Could not read from remote repository|unable to access '|Could not resolve host|remote end hung up|early EOF" :remote-unavailable]
   [#"already exists and is not an empty directory|(?m)^fatal: '.*' already exists$" :already-exists]
   [#"contains modified or untracked files, use --force" :would-overwrite]
   [#"cannot remove a locked working tree" :locked]
   [#"(?m)^fatal: '.*' is not a working tree$" :path-not-found]
   [#"src refspec .* does not match any|find remote ref |Remote branch .* not found in upstream" :unknown-revision]
   [#"You have nothing to amend" :no-commits]
   [#"does not have any commits yet" :no-commits]
   [#"unknown revision|bad revision|Needed a single revision|[Nn]ot a valid object name|invalid reference|not something we can merge|Failed to resolve '"
    :unknown-revision]])

(def ^:private out-patterns
  ;; Some commands explain a failure on stdout. File names there are indented.
  [[#"(?m)^Automatic merge failed.*" :conflict]
   [#"(?m)^CONFLICT \(.*|^.*: needs merge$" :conflict]
   [#"(?m)^(?:nothing to commit|nothing added to commit|no changes added to commit).*"
    :nothing-to-commit]])

(defn classify
  "The error kind for a failed git command."
  [{:keys [out err]}]
  (or (some (fn [[re kind]] (when (re-find re err) kind)) patterns)
      (some (fn [[re kind]] (when (re-find re (str out)) kind)) out-patterns)
      :command-failed))

(def ^:private rerere
  "Notes that git prints about a conflict when `rerere.enabled` is true."
  #"^(?:Recorded preimage for|Recorded resolution for|Resolved|Staged) '")

(defn summary
  "The line of git output that best describes a failure."
  [{:keys [out err exit]}]
  (let [lines (remove #(or (str/blank? %) (re-find rerere %)) (str/split-lines err))]
    (or (some #(second (re-find #"^(?:fatal|error): (.*)" %)) lines)
        (first lines)
        (some (fn [[re]] (re-find re (str out))) out-patterns)
        (str "git exited with status " exit))))

(defn command-error
  "The exception for a git command that exited with a failure status."
  [op result]
  (error op (classify result) (summary result) result))

(defn reject!
  "Throw `:invalid-options` for the option at `path`."
  [op path message]
  (throw (error op :invalid-options
                (str "Invalid options: " (pr-str path) " " message)
                {:problems [{:path path :problem :invalid :message message}]})))

(defn check-options!
  "Throw `:invalid-options` unless `opts` matches `schema`."
  [op schema opts]
  (when-let [found (seq (check/problems schema [] opts))]
    (throw (error op :invalid-options
                  (str "Invalid options: " (check/describe found))
                  {:problems (vec found)}))))
