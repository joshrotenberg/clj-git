(ns clj-git.impl.parse
  "Pure functions from git output to data. A function returns nil when the
  output does not have the expected form."
  (:require [clojure.string :as str]))

(defn chomp
  "Remove one trailing newline. Paths can end in whitespace, so do not trim."
  [s]
  (if (str/ends-with? s "\n") (subs s 0 (dec (count s))) s))

(defn repository
  "Parse `rev-parse` output with one line each for the git directory, common
  directory, bare flag, work tree flag and object format."
  [out]
  (let [lines (str/split (chomp out) #"\n" -1)]
    (when (= 5 (count lines))
      (let [[git-dir common-dir bare inside object-format] lines]
        {:git-dir git-dir
         :common-dir common-dir
         :bare? (= "true" bare)
         :inside-work-tree? (= "true" inside)
         :linked-worktree? (not= git-dir common-dir)
         :object-format (keyword object-format)}))))
