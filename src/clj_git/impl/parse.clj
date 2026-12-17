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

(def ^:private change-status
  {\M :modified \T :type-changed \A :added \D :deleted \R :renamed \C :copied})

(def ^:private conflict-status
  {"DD" :both-deleted
   "AU" :added-by-us
   "UD" :deleted-by-them
   "UA" :added-by-them
   "DU" :deleted-by-us
   "AA" :both-added
   "UU" :both-modified})

(defn- fields
  "Split a record into `n` fields. The last field keeps its spaces."
  [record n]
  (let [parts (str/split record #" " n)]
    (when (= n (count parts)) parts)))

(defn- submodule [s]
  (when (str/starts-with? s "S")
    {:submodule {:new-commits? (= \C (nth s 1 nil))
                 :modified? (= \M (nth s 2 nil))
                 :untracked? (= \U (nth s 3 nil))}}))

(defn- add-changes
  "Add an entry to `:staged`, `:unstaged` or both, from the two status letters.
  `origin` holds the keys that apply only to the side with the rename."
  [status [x y] path sub origin]
  (let [entry (fn [code]
                (when-let [kind (change-status code)]
                  (merge {:path path :status kind}
                         sub
                         (when (#{:renamed :copied} kind) origin))))
        staged (entry x)
        unstaged (entry y)]
    (when (and (or staged (= \. x)) (or unstaged (= \. y)))
      (cond-> status
        staged (update :staged conj staged)
        unstaged (update :unstaged conj unstaged)))))

(defn- branch-header [status record]
  (let [[_ k v] (str/split record #" " 3)]
    (case k
      "branch.oid" (if (= "(initial)" v)
                     (assoc-in status [:branch :unborn?] true)
                     (assoc-in status [:branch :oid] v))
      "branch.head" (if (= "(detached)" v)
                      (assoc-in status [:branch :detached?] true)
                      (assoc-in status [:branch :name] v))
      "branch.upstream" (assoc-in status [:branch :upstream] v)
      "branch.ab" (when-let [[_ ahead behind] (re-matches #"\+(\d+) -(\d+)" (str v))]
                    (update status :branch assoc
                            :ahead (parse-long ahead)
                            :behind (parse-long behind)))
      ;; Git documents that unknown headers must be ignored.
      status)))

(defn- status-record
  "Add one record to `status`. Return [status remaining-records], or nil."
  [status [record & more]]
  (let [with (fn [status] (when status [status more]))]
    (case (first record)
      \# (with (branch-header status record))
      \1 (when-let [[_ xy sub _ _ _ _ _ path] (fields record 9)]
           (with (add-changes status xy path (submodule sub) nil)))
      \2 (when-let [[_ xy sub _ _ _ _ _ score path] (fields record 10)]
           (when-let [origin (first more)]
             (when-let [similarity (parse-long (subs score 1))]
               (when-let [status (add-changes status xy path (submodule sub)
                                              {:orig-path origin
                                               :similarity similarity})]
                 [status (rest more)]))))
      \u (when-let [[_ xy sub _ _ _ _ _ _ _ path] (fields record 11)]
           (when-let [kind (conflict-status xy)]
             (with (update status :conflicted conj
                           (merge {:path path :status kind} (submodule sub))))))
      \? (when-let [[_ path] (fields record 2)]
           (with (update status :untracked conj {:path path :status :untracked})))
      \! (when-let [[_ path] (fields record 2)]
           (with (update status :ignored (fnil conj [])
                         {:path path :status :ignored})))
      nil)))

(defn status
  "Parse `git status --porcelain=v2 -z --branch`."
  [out]
  (loop [status {:branch {:name nil :oid nil :detached? false :unborn? false
                          :upstream nil :ahead nil :behind nil}
                 :staged [] :unstaged [] :untracked [] :conflicted []}
         records (butlast (str/split out #"\u0000" -1))]
    (if (empty? records)
      (assoc status :clean? (every? #(empty? (% status))
                                    [:staged :unstaged :untracked :conflicted]))
      (when-let [[status records] (status-record status records)]
        (recur status records)))))
