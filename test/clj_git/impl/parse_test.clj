(ns clj-git.impl.parse-test
  (:require [clj-git.impl.parse :as parse]
            [clj-git.schema :as schema]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [malli.core :as m])
  (:import [java.util Locale]))

(deftest counts
  (is (= [3] (parse/counts "3\n")))
  (is (= [3 0] (parse/counts "3\t0\n")))
  (is (= [12] (parse/counts "12")))
  (is (nil? (parse/counts "")))
  (is (nil? (parse/counts "3 0\n")))
  (is (nil? (parse/counts "-1\n")))
  (is (nil? (parse/counts "3\n4\n"))))

(deftest chomp
  (are [in out] (= out (parse/chomp in))
    "a\n" "a", "a" "a", "a \n\n" "a \n", "" ""))

(deftest repository
  (is (= {:git-dir "/r/.git/worktrees/w" :common-dir "/r/.git" :bare? false
          :inside-work-tree? true :linked-worktree? true :object-format :sha1}
         (parse/repository "/r/.git/worktrees/w\n/r/.git\nfalse\ntrue\nsha1\n")))
  (is (nil? (parse/repository "unexpected"))))

(def ^:private oid (str/join (repeat 40 "a")))

(defn- z [& records]
  (str/join (map #(str % "\u0000") records)))

(defn- ordinary [xy sub path]
  (str/join " " ["1" xy sub "100644" "100644" "100644" oid oid path]))

(deftest status-branch
  (let [branch #(:branch (parse/status (apply z %&)))]
    (is (= {:name "main" :oid oid :detached? false :unborn? false
            :upstream "origin/main" :ahead 2 :behind 10}
           (branch (str "# branch.oid " oid) "# branch.head main"
                   "# branch.upstream origin/main" "# branch.ab +2 -10")))
    (is (= {:name "main" :oid nil :detached? false :unborn? true
            :upstream nil :ahead nil :behind nil}
           (branch "# branch.oid (initial)" "# branch.head main" "# stash 3")))))

(deftest status-entries
  (testing "each side of a file with both changes"
    (is (= {:staged [{:path "n w" :status :renamed :orig-path "o d" :similarity 90}]
            :unstaged [{:path "n w" :status :modified}]}
           (-> (parse/status
                (z (str/join " " ["2" "RM" "N..." "100644" "100644" "100644"
                                  oid oid "R90" "n w"])
                   "o d"))
               (select-keys [:staged :unstaged])))))
  (testing "submodules"
    (is (= [{:path "s" :status :modified
             :submodule {:new-commits? true :modified? false :untracked? true}}]
           (:unstaged (parse/status (z (ordinary ".M" "SC.U" "s")))))))
  (testing "output in an unknown form"
    (are [out] (nil? (parse/status out))
      (z "garbage")
      "? unterminated"
      (z "1 .M N...")
      (z (ordinary "Q." "N..." "a"))
      (z "u QQ N... 1 1 1 1 a b c p")
      (z "2 R. N... 1 1 1 a b R100 no-origin"))))

(def ^:private path-gen
  (gen/not-empty (gen/fmap #(str/replace % "\u0000" "") gen/string)))

(deftest status-properties
  (testing "any path survives parsing"
    (let [result
          (tc/quick-check
           200
           (prop/for-all [paths (gen/vector (gen/such-that seq path-gen) 0 5)]
                         (let [parsed (parse/status
                                       (apply z (mapcat #(vector (ordinary "M." "N..." %)
                                                                 (str "? " %)
                                                                 (str "u UU N... 1 1 1 1 a b c " %))
                                                        paths)))]
                           (and (m/validate schema/Status parsed)
                                (= paths
                                   (map :path (:staged parsed))
                                   (map :path (:untracked parsed))
                                   (map :path (:conflicted parsed)))))))]
      (is (:pass? result) (pr-str (:shrunk result)))))
  (testing "any text gives a valid status or nil"
    (let [record (gen/fmap (fn [[prefix s]] (str prefix s))
                           (gen/tuple (gen/elements ["" "1 " "2 R. " "u UU " "? " "# branch.ab "])
                                      gen/string))
          result (tc/quick-check
                  500
                  (prop/for-all [records (gen/vector record 0 4)]
                                (let [parsed (parse/status (apply z records))]
                                  (or (nil? parsed) (map? parsed)))))]
      (is (:pass? result) (pr-str (:shrunk result))))))

(deftest resolved-rev
  (are [out expected] (= expected (parse/resolved-rev out))
    (str oid " commit 12\n") {:oid oid :type :commit}
    "nope missing\n" :missing
    "ab ambiguous\n" :missing
    (str oid " missing\n") :missing
    (str "0" oid " commit 12\n") nil
    "HEAD\n" nil
    "" nil))

(deftest log
  (is (= [] (parse/log "")))
  (is (nil? (parse/log "unterminated")))
  (is (nil? (parse/log (z "too" "few"))))
  (is (= {:name "a" :email "" :date nil}
         (:author (first (parse/log (z oid oid "" "a" "" "" "c" "c@x" "d" "" ""))))))
  (testing "any message survives parsing"
    (let [text (gen/fmap #(str/replace % "\u0000" "") gen/string)
          result (tc/quick-check
                  200
                  (prop/for-all [messages (gen/vector text 0 4)]
                                (= messages
                                   (map :message
                                        (parse/log (apply z (mapcat #(vector oid oid oid "a" "e" "d" "c"
                                                                             "e" "d" "s" (str % "\n"))
                                                                    messages)))))))]
      (is (:pass? result) (pr-str (:shrunk result))))))

(defn- raw [code & paths]
  (apply z (str ":100644 100644 a b " code) paths))

(deftest diff-output-in-an-unknown-form
  (testing "file records"
    (are [out] (nil? (parse/changed-files out))
      "junk"
      (raw "Q" "a")
      ":100644 100644 a b M\u0000unterminated"
      (raw "R100" "only-one")
      (str (raw "M" "a") (z "1\tbad"))
      (str (raw "M" "a") "trailing")))
  (testing "patches"
    (let [records (str (raw "M" "a") (z "1\t1\ta"))]
      (is (= [[:deleted "x"] [:added "y"]]
             (-> (parse/diff (str records "\u0000diff --git a/a b/a\n@@ -1 +1 @@\n-x\n+y\n"))
                 first :hunks first :lines)))
      (are [patch] (nil? (parse/diff (str records patch)))
        ""
        "\u0000"
        "\u0000@@ -1 +1 @@\n-x\n+y\n"
        "\u0000diff --git a/a b/a\n@@ -1 +1 @@\n-x\n"
        "\u0000diff --git a/a b/a\n@@ -1 +1 @@\n?x\n+y\n"
        "\u0000diff --git a/a b/a\n@@ bad @@\n"
        "\u0000diff --git a/a b/a\ndiff --git a/b b/b\n"))))

(deftest tree-and-blob
  (are [out expected] (= expected (parse/tree-and-blob out))
    (str oid " tree 1\n" oid " blob 2\n") [oid oid]
    (str oid " tree 1\nx:a\nb missing\n") [oid nil]
    (str oid " tree 1\n" oid " tree 2\n") [oid nil]
    (str oid " tree 1\n" oid " submodule\n") [oid nil]
    "x^{tree} missing\nx:a missing\n" [nil nil]
    "x^{tree} missing\n" nil
    "" nil))

(deftest ref-output-in-an-unknown-form
  (are [out] (and (nil? (parse/branches out)) (nil? (parse/tags out)))
    "refs/heads/main\n"
    (str (z "a" "b") "\n")
    (z "a" "b" "c" "d" "e" "f" "g")))

(deftest old-tags-without-a-tagger
  (is (= {:annotated? true :tagger nil :subject "s"}
         (-> (parse/tags (str (z "refs/tags/v" oid "tag" oid "commit" "" "" "" "s") "\n"))
             first
             (select-keys [:annotated? :tagger :subject])))))

(deftest setup-output-in-an-unknown-form
  (are [f out] (nil? (f out))
    parse/worktrees ""
    parse/worktrees "worktree /a\n"
    parse/worktrees (z "HEAD x" "")
    parse/worktrees (z "worktree /a" "")
    parse/remotes "origin\n"
    parse/remotes "origin\thttps://h/x\n"
    parse/config "local"
    parse/config (z "local" "file:x")))

(deftest malformed-output
  (are [parse out] (nil? (parse out))
    parse/repository "/g\n/g\nfalse\nmaybe\nsha1\n"
    parse/status (z (str "2 R. N... 1 1 1 " oid " " oid " R101 b") "a")
    parse/status (z (str "2 R. N... 1 1 1 " oid " " oid "  b") "a")
    parse/status (z "? ")
    parse/status (z "# branch.oid main")
    parse/log (z "HEAD" oid "" "a" "" "" "c" "c@x" "d" "" "")
    parse/branches (str (z "refs/heads/a" oid "" "" "" "" "" "" oid "" "" "" "" "") "\n")
    parse/branches (str (z "refs/heads/a" oid "" "refs/heads/b" "[unknown]" "" "") "\n")
    parse/config (z "local" "file:x" "no-section\nvalue")
    parse/fetched (str "* 0000 " oid " refs/heads/x\n")
    parse/stashes (z "stash@{0}" "s" "d"))
  (testing "counts for a file that is not in the list of changes"
    (is (nil? (parse/changed-files (z ":100644 100644 01e79c3 0000000 M" "a" "1\t1\tb"))))))

(deftest config-keys-do-not-depend-on-the-language-of-the-user
  ;; In Turkish, the lower case of I is not i.
  (let [default (Locale/getDefault)]
    (try
      (Locale/setDefault (Locale/forLanguageTag "tr"))
      (is (= "include.MY.ID.insteadof" (parse/config-key "INCLUDE.MY.ID.INSTEADOF")))
      (finally (Locale/setDefault default)))))
