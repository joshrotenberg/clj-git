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
       "--no-show-signature"]
      (cond->
       all? (conj "--all")
       limit (conj (str "--max-count=" limit))
       skip (conj (str "--skip=" skip))
       follow? (conj "--follow")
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

(defn- diff-command
  "A `git diff` command with `output` flags. Every setting that changes the form
  of the output is explicit."
  [output {:keys [staged? from to merge-base? paths renames?]
           :or {renames? true}}]
  (-> ["--no-optional-locks" "diff"]
      (into output)
      (into ["--no-color" "--no-ext-diff" "--no-textconv" "--no-relative"
             "--default-prefix" "--submodule=short" "--inter-hunk-context=0"
             (if renames? "--find-renames" "--no-renames")])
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
