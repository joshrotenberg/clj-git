(ns clj-git.impl.parse
  "Pure functions from git output to data. A function returns nil when the
  output does not have the expected form."
  (:require [clojure.string :as str])
  (:import [java.util Locale]))

(defn- lower-case
  "`str/lower-case` uses the language of the user. In Turkish, I does not become i."
  [s]
  (.toLowerCase ^String s Locale/ROOT))

(defn chomp
  "Remove one trailing newline. Paths can end in whitespace, so do not trim."
  [s]
  (if (str/ends-with? s "\n") (subs s 0 (dec (count s))) s))

(defn counts
  "Parse `rev-list --count` output: one or more counts on one line, separated by
  tabs, as a vector of numbers."
  [s]
  (when-let [[_ line] (re-matches #"(\d+(?:\t\d+)*)\n?" s)]
    (mapv parse-long (str/split line #"\t"))))

(defn- oid? [s]
  (boolean (and s (re-matches #"[0-9a-f]{40}|[0-9a-f]{64}" s))))

(def ^:private object-type
  {"commit" :commit "tree" :tree "blob" :blob "tag" :tag})

(defn- all-valid
  "`items` as a vector, or nil when one of them is nil."
  [items]
  (let [items (vec items)]
    (when (every? some? items) items)))

(defn repository
  "Parse `rev-parse` output with one line each for the git directory, common
  directory, bare flag, work tree flag and object format."
  [out]
  (let [lines (str/split (chomp out) #"\n" -1)]
    (when (= 5 (count lines))
      (let [[git-dir common-dir bare inside object-format] lines
            flag? #{"true" "false"}]
        (when (and (flag? bare) (flag? inside) (#{"sha1" "sha256"} object-format))
          {:git-dir git-dir
           :common-dir common-dir
           :bare? (= "true" bare)
           :inside-work-tree? (= "true" inside)
           :linked-worktree? (not= git-dir common-dir)
           :object-format (keyword object-format)})))))

(defn symbolic-ref
  "The branch name in `symbolic-ref HEAD` output."
  [out]
  (str/replace-first (chomp out) #"^refs/heads/" ""))

(defn resolved-rev
  "Parse one `cat-file --batch-check` answer. `:missing` when there is no such
  object, its abbreviated name is ambiguous, or it is the commit of a submodule
  and not in this repository."
  [out]
  (if (re-matches #"(?s).* (?:missing|ambiguous|submodule)\n" out)
    :missing
    (when-let [[_ oid type] (re-matches #"([0-9a-f]+) (commit|tree|blob|tag) \d+\n" out)]
      (when (oid? oid)
        {:oid oid :type (object-type type)}))))

(defn tree-and-blob
  "The ids of a tree and a blob from a `cat-file --batch-check` answer to two
  names. An id is nil when the name is missing or names another type. A path in
  the answer can contain newlines."
  [out]
  (when (re-matches #"(?s)[^\n]* (?:missing|ambiguous|submodule|\d+)\n.* (?:missing|ambiguous|submodule|\d+)\n" out)
    (let [[_ tree blob] (re-matches #"(?s)(?:([0-9a-f]{40,64}) tree \d+|[^\n]*)\n(?:([0-9a-f]{40,64}) blob \d+\n|.*)" out)]
      [tree blob])))

(defn- nul-terminated
  "Split text into the fields that end in NUL. Nil when the last one does not."
  [out]
  (let [parts (str/split out #"\u0000" -1)]
    (when (= "" (peek parts)) (pop parts))))

(defn- commit
  [[oid tree parents an ae ad cn ce cd subject message]]
  (let [person (fn [name email date]
                 {:name name :email email :date (when-not (= "" date) date)})
        parents (if (= "" parents) [] (str/split parents #" "))]
    (when (every? oid? (list* oid tree parents))
      {:oid oid
       :tree tree
       :parents parents
       :author (person an ae ad)
       :committer (person cn ce cd)
       :subject subject
       :message (chomp message)})))

(defn log
  "Parse `git log -z` output in the format of `args/log`. Commit messages cannot
  contain NUL, so every record has the same number of fields."
  [out]
  (when-let [fields (nul-terminated out)]
    (when (zero? (mod (count fields) 11))
      (all-valid (map commit (partition 11 fields))))))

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

(defn- similarity
  "A percentage as a number, or nil."
  [s]
  (when-let [n (some-> s parse-long)]
    (when (<= 0 n 100) n)))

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
    (when (and (not= "" path)
               (not= "" (:orig-path origin))
               (or staged (= \. x))
               (or unstaged (= \. y)))
      (cond-> status
        staged (update :staged conj staged)
        unstaged (update :unstaged conj unstaged)))))

(defn- branch-header [status record]
  (let [[_ k v] (str/split record #" " 3)]
    (case k
      "branch.oid" (if (= "(initial)" v)
                     (assoc-in status [:branch :unborn?] true)
                     (when (oid? v) (assoc-in status [:branch :oid] v)))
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
             (when-let [similarity (similarity (second (re-matches #"[RC](\d+)" score)))]
               (when-let [status (add-changes status xy path (submodule sub)
                                              {:orig-path origin
                                               :similarity similarity})]
                 [status (rest more)]))))
      \u (when-let [[_ xy sub _ _ _ _ _ _ _ path] (fields record 11)]
           (when-let [kind (when (not= "" path) (conflict-status xy))]
             (with (update status :conflicted conj
                           (merge {:path path :status kind} (submodule sub))))))
      \? (when-let [[_ path] (re-matches #"(?s)\? (.+)" record)]
           (with (update status :untracked conj {:path path :status :untracked})))
      \! (when-let [[_ path] (re-matches #"(?s)! (.+)" record)]
           (with (update status :ignored (fnil conj [])
                         {:path path :status :ignored})))
      nil)))

(defn status
  "Parse `git status --porcelain=v2 -z --branch`."
  [out]
  (when-let [records (nul-terminated out)]
    (loop [status {:branch {:name nil :oid nil :detached? false :unborn? false
                            :upstream nil :ahead nil :behind nil}
                   :staged [] :unstaged [] :untracked [] :conflicted []}
           records records]
      (if (empty? records)
        (assoc status :clean? (every? #(empty? (% status))
                                      [:staged :unstaged :untracked :conflicted]))
        (when-let [[status records] (status-record status records)]
          (recur status records))))))

;; Diffs. The output of `git diff -z --raw --numstat --patch` is a raw record for
;; every file, a numstat record for files with content changes, an empty field and
;; the patch. Paths in the patch are quoted, so they are taken from the raw
;; records and the sections of the patch are matched by position.

(defn- token
  "The text from `start` to the next NUL, and the position after it."
  [s start]
  (when-let [end (str/index-of s "\u0000" start)]
    [(subs s start end) (inc end)]))

(defn- mode [s]
  (when-not (= "000000" s) s))

(defn- raw-record [out start]
  (when-let [[header after-header] (token out start)]
    (when-let [[_ old-mode new-mode code score]
               (re-matches #":(\d{6}) (\d{6}) [0-9a-f.]+ [0-9a-f.]+ ([A-Z])(\d*)" header)]
      (when-let [status (get (assoc change-status \U :unmerged) (first code))]
        (when-let [[path after-path] (token out after-header)]
          (let [file {:status status
                      :old-mode (mode old-mode)
                      :new-mode (mode new-mode)}]
            (if (#{:renamed :copied} status)
              (when-let [[new-path end] (token out after-path)]
                (when-let [similarity (similarity score)]
                  (when-not (or (= "" path) (= "" new-path))
                    [(assoc file :path new-path :orig-path path :similarity similarity)
                     end])))
              (when-not (= "" path)
                [(assoc file :path path) after-path]))))))))

(defn- numstat-record
  "Parse a record to [[path counts] end]. A renamed file has an empty path and
  then the old and the new path."
  [out start]
  (when-let [[record end] (token out start)]
    (when-let [[_ additions deletions path]
               (re-matches #"(?s)(\d+|-)\t(\d+|-)\t(.*)" record)]
      (let [counts {:binary? (= "-" additions)
                    :additions (parse-long additions)
                    :deletions (parse-long deletions)}]
        (if (= "" path)
          (when-let [[_ end] (token out end)]
            (when-let [[new-path end] (token out end)]
              [[new-path counts] end]))
          [[path counts] end])))))

(defn- records
  "Read records with `read-record` while the character at the position satisfies
  `starts?`. Return [records end], or nil when one is malformed."
  [out start starts? read-record]
  (loop [found [] position start]
    (if (and (< position (count out)) (starts? (nth out position)))
      (when-let [[record end] (read-record out position)]
        (recur (conj found record) end))
      [found position])))

(defn- file-records
  "Return [files end] for the raw and numstat records at the start of `out`."
  [out]
  (when-let [[files end] (records out 0 #{\:} raw-record)]
    (when-let [[stats end] (records out end (set "0123456789-") numstat-record)]
      (let [stats (into {} stats)
            ;; Git leaves out files whose content is the same.
            unchanged {:binary? false :additions 0 :deletions 0}]
        (when (every? (set (map :path files)) (keys stats))
          [(mapv #(merge % (get stats (:path %) unchanged)) files) end])))))

(defn changed-files
  "Parse `git diff -z --raw --numstat`."
  [out]
  (when-let [[files end] (file-records out)]
    (when (= end (count out)) files)))

(defn diff-stat
  "Totals for parsed files."
  [files]
  {:files (count files)
   :additions (transduce (keep :additions) + files)
   :deletions (transduce (keep :deletions) + files)})

(defn- hunk-header [line]
  (when-let [[_ old-start old-lines new-start new-lines section]
             (re-matches #"(?s)@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@ ?(.*)" line)]
    {:old-start (parse-long old-start)
     :old-lines (if old-lines (parse-long old-lines) 1)
     :new-start (parse-long new-start)
     :new-lines (if new-lines (parse-long new-lines) 1)
     :section section
     :lines []
     :old-no-newline? false
     :new-no-newline? false}))

(defn- hunk
  "Parse the hunk that starts at index `start` of `lines`. The line counts in the
  header decide where it ends, so its content cannot look like a header. Return
  [hunk end], or nil."
  [lines start]
  (when-let [header (hunk-header (nth lines start))]
    (loop [hunk header
           i (inc start)
           old-left (:old-lines header)
           new-left (:new-lines header)]
      (let [line (get lines i)
            text (if (seq line) (subs line 1) "")
            add (fn [kind] (update hunk :lines conj [kind text]))]
        (cond
          (and line (str/starts-with? line "\\"))
          (let [kind (first (peek (:lines hunk)))]
            (recur (cond-> hunk
                     (#{:context :deleted} kind) (assoc :old-no-newline? true)
                     (#{:context :added} kind) (assoc :new-no-newline? true))
                   (inc i) old-left new-left))

          (and (zero? old-left) (zero? new-left)) [hunk i]
          (or (nil? line) (neg? old-left) (neg? new-left)) nil

          :else
          ;; diff.suppressBlankEmpty removes the space from empty context lines.
          (case (first line)
            (\space nil) (recur (add :context) (inc i) (dec old-left) (dec new-left))
            \+ (recur (add :added) (inc i) old-left (dec new-left))
            \- (recur (add :deleted) (inc i) (dec old-left) new-left)
            nil))))))

(defn- patch-sections
  "Parse a patch to a vector with the hunks of each section, or nil."
  [patch]
  (let [lines (str/split (chomp patch) #"\n" -1)]
    (loop [sections [] i 0]
      (let [line (get lines i)]
        (cond
          (nil? line) sections

          (or (str/starts-with? line "diff --git ")
              (str/starts-with? line "* Unmerged path "))
          (recur (conj sections []) (inc i))

          (str/starts-with? line "@@ ")
          (when (seq sections)
            (when-let [[hunk end] (hunk lines i)]
              (recur (conj (pop sections) (conj (peek sections) hunk)) end)))

          :else (recur sections (inc i)))))))

(defn diff
  "Parse `git diff -z --raw --numstat --patch`."
  [out]
  (when-let [[files end] (file-records out)]
    (cond
      (= end (count out)) (when (empty? files) [])
      (= \u0000 (nth out end))
      (when-let [sections (patch-sections (subs out (inc end)))]
        ;; Git shows a type change as a deletion and an addition.
        (let [size #(if (= :type-changed (:status %)) 2 1)]
          (when (= (count sections) (transduce (map size) + files))
            (loop [result [] files files sections sections]
              (if-let [file (first files)]
                (let [[own others] (split-at (size file) sections)]
                  (recur (conj result (assoc file :hunks (vec (mapcat identity own))))
                         (rest files) others))
                result))))))))

;; Refs

(defn- ref-records
  "Split `for-each-ref` output into records of `n` fields. Every field ends in NUL
  and every record in a newline."
  [out n]
  (if (= "" out)
    []
    (when (str/ends-with? out "\u0000\n")
      (let [fields (nul-terminated (chomp out))
            records (partition n fields)]
        ;; A record starts with the newline of the record before it.
        (when (and (zero? (mod (count fields) n))
                   (every? #(str/starts-with? (first %) "\n") (rest records)))
          (cons (first records)
                (map (fn [[ref & more]] (cons (subs ref 1) more)) (rest records))))))))

(defn- short-ref [ref]
  (str/replace-first ref #"^refs/(?:heads|remotes|tags)/" ""))

(defn- non-empty [s]
  (when-not (= "" s) s))

(defn- tracking
  "Parse `%(upstream:track)`, such as \"[ahead 1, behind 2]\". The text is empty
  when the branches are equal."
  [upstream track]
  (cond
    (or (= "" upstream) (= "[gone]" track))
    {:ahead nil :behind nil}

    (re-matches #"|\[(?:ahead \d+|behind \d+|ahead \d+, behind \d+)\]" track)
    {:ahead (parse-long (or (second (re-find #"ahead (\d+)" track)) "0"))
     :behind (parse-long (or (second (re-find #"behind (\d+)" track)) "0"))}))

(defn branches [out]
  (when-let [records (ref-records out 7)]
    (all-valid
     (for [[ref oid head upstream track symref worktree] records]
       (when-let [tracking (and (oid? oid) (str/starts-with? ref "refs/")
                                (tracking upstream track))]
         (cond-> (merge {:name (short-ref ref)
                         :ref ref
                         :remote? (str/starts-with? ref "refs/remotes/")
                         :oid oid
                         :current? (= "*" head)
                         :upstream (some-> (non-empty upstream) short-ref)
                         :worktree (non-empty worktree)}
                        tracking)
           (not= "" symref) (assoc :symref symref)))))))

(defn tags [out]
  (when-let [records (ref-records out 9)]
    (all-valid
     (for [[ref oid type target-oid target-type name email date subject] records
           :let [annotated? (= "tag" type)
                 target (if annotated? [target-oid target-type] [oid type])]]
       (when (and (oid? oid) (oid? (first target)) (object-type (second target))
                  (str/starts-with? ref "refs/"))
         {:name (short-ref ref)
          :ref ref
          :oid oid
          :annotated? annotated?
          :target {:oid (first target) :type (object-type (second target))}
          ;; Old tags can have no tagger.
          :tagger (when (and annotated? (not= "" name))
                    {:name name :email email :date (non-empty date)})
          ;; For a lightweight tag git gives the subject of the commit.
          :subject (when annotated? subject)})))))

;; Work trees, remotes and configuration

(defn- worktree [lines]
  (let [attributes (into {} (map #(let [[k v] (str/split % #" " 2)] [k v])) lines)
        {:strs [worktree HEAD branch]} attributes
        has? #(contains? attributes %)]
    (when (and worktree (if HEAD (oid? HEAD) (has? "bare")))
      (cond-> {:path worktree
               :bare? (has? "bare")
               ;; All zeros before the first commit.
               :oid (when-not (or (nil? HEAD) (re-matches #"0+" HEAD)) HEAD)
               :branch (some-> branch short-ref)
               :detached? (has? "detached")
               :locked? (has? "locked")
               :prunable? (has? "prunable")}
        (has? "locked") (assoc :lock-reason (attributes "locked"))
        (has? "prunable") (assoc :prunable-reason (attributes "prunable"))))))

(defn worktrees
  "Parse `git worktree list --porcelain -z`. An empty field ends each record, and
  the first record is the main work tree."
  [out]
  (when (str/ends-with? out "\u0000\u0000")
    (let [items (->> (nul-terminated out)
                     (partition-by #(= "" %))
                     (remove #(= [""] %))
                     (map worktree))]
      (when (every? some? items)
        (vec (map-indexed (fn [i item] (assoc item :main? (zero? i))) items))))))

(defn remotes
  "Parse `git remote --verbose`. A remote without a URL has one line with only its
  name. A partial clone has a filter after `(fetch)`."
  [out]
  (let [lines (when-not (= "" out) (str/split (chomp out) #"\n" -1))
        parsed (map #(re-matches #"(?s)([^\t]+)\t(?:(.*) \((fetch|push)\)(?: \[[^\]]*\])?)?" %)
                    lines)]
    (when (every? some? parsed)
      (->> parsed
           (partition-by second)
           (mapv (fn [group]
                   (let [urls (fn [kind] (for [[_ _ url k] group :when (= kind k)] url))]
                     {:name (second (first group))
                      :fetch-url (first (urls "fetch"))
                      :push-urls (vec (urls "push"))})))))))

(def ^:private config-scope
  {"system" :system "global" :global "local" :local "worktree" :worktree
   "command" :command "unknown" :unknown})

(defn config
  "Parse `git config --null --show-scope --show-origin --list`: scope, origin, and
  the key with its value after a newline. There is no newline when the entry has
  no value."
  [out]
  (if (= "" out)
    []
    (when (str/ends-with? out "\u0000")
      (let [fields (nul-terminated out)]
        (when (zero? (mod (count fields) 3))
          (all-valid
           (for [[scope origin entry] (partition 3 fields)
                 :let [[key value] (str/split entry #"\n" 2)]]
             ;; Every key has a section and a name.
             (when (and (config-scope scope) (re-matches #"(?s)[^.]+\..+" key))
               {:key key :value value :scope (config-scope scope) :origin origin}))))))))

(defn config-key
  "The form in which git prints a key. Only the subsection, between the first and
  the last dot, is case-sensitive."
  [key]
  (let [start (str/index-of key ".")
        end (str/last-index-of key ".")]
    (str (lower-case (subs key 0 start))
         (subs key start end)
         (lower-case (subs key end)))))

(defn created?
  "Whether `git init` made a new repository. Nil for other output."
  [out]
  (cond
    (str/starts-with? out "Initialized empty ") true
    (str/starts-with? out "Reinitialized existing ") false))

(defn merge-result
  "What `git merge` did. It prints nothing when the current branch had no
  commits."
  [out]
  (cond
    (re-find #"(?m)^Already up to date" out) :up-to-date
    (re-find #"(?m)^Merge made by " out) :merged
    (re-find #"(?m)^Fast-forward$|\A\z" out) :fast-forward))

(defn stashes [out]
  (if (= "" out)
    []
    (when (str/ends-with? out "\u0000")
      (let [fields (nul-terminated out)]
        (when (zero? (mod (count fields) 3))
          (all-valid (map-indexed (fn [i [oid subject date]]
                                    (when (oid? oid)
                                      {:index i :oid oid :subject subject :date date}))
                                  (partition 3 fields))))))))

(defn fetched
  "Lines of `git fetch --porcelain`: a flag, the old id, the new id and the ref."
  [out]
  (let [id #(when-not (re-matches #"0+" %) %)
        updates (for [line (str/split-lines out) :when (not= "" line)]
                  (when-let [[_ flag old new ref]
                             (re-matches #"(?s)([ +\-t*!=]) ([0-9a-f]+) ([0-9a-f]+) (.+)" line)]
                    (when (and (oid? old) (oid? new))
                      {:ref ref
                       :result ({" " :fast-forward "+" :forced "-" :pruned "t" :tag-updated
                                 "*" :created "!" :rejected "=" :up-to-date} flag)
                       :old-oid (id old)
                       :new-oid (id new)})))]
    (all-valid updates)))

(defn pushed
  "Lines of `git push --porcelain`: a flag, `from:to` and a summary, with tabs
  between them. Hooks and other messages can add lines."
  [out]
  (into []
        (keep (fn [line]
                (when-let [[_ flag from to summary]
                           (re-matches #"(?s)([ +\-*!=])\t([^\t:]*):([^\t]*)\t(.*)" line)]
                  (cond-> {:from from
                           :to to
                           :result ({" " :fast-forward "+" :forced "-" :deleted
                                     "*" :created "!" :rejected "=" :up-to-date} flag)}
                    (= "!" flag) (assoc :reason
                                        (or (second (re-find #"(?s)\((.*)\)\s*$" summary))
                                            summary))))))
        (str/split-lines out)))
