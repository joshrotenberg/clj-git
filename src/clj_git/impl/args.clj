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

(defn status [{:keys [untracked ignored? renames? paths] :or {renames? true}}]
  (-> ["--no-optional-locks" "status" "--porcelain=v2" "-z" "--branch"
       (if renames? "--find-renames" "--no-renames")]
      (cond->
       untracked (conj (str "--untracked-files=" (name untracked)))
       ignored? (conj "--ignored"))
      (into (pathspecs paths))))
