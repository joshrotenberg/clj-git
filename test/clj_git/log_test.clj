(ns clj-git.log-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(deftest current-branch
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [current #(valid schema/CurrentBranch (git/current-branch (opts dir)))
          agrees #(is (= (current)
                         (select-keys (:branch (git/status (opts dir)))
                                      [:name :oid :detached? :unborn?])))]
      (is (= {:name "main" :oid nil :detached? false :unborn? true} (current)))
      (agrees)
      (repo/commit-file! dir "a" "1" "one")
      (let [oid (repo/sh dir "rev-parse" "HEAD")]
        (is (= {:name "main" :oid oid :detached? false :unborn? false} (current)))
        (repo/sh dir "switch" "-q" "-c" "feat/☃")
        (is (= "feat/☃" (:name (current))))
        (agrees)
        (repo/sh dir "switch" "-q" "--detach")
        (is (= {:name nil :oid oid :detached? true :unborn? false} (current)))
        (agrees)
        (testing "a branch with the name that git prints for a detached HEAD"
          (repo/sh dir "switch" "-q" "-c" "(detached)")
          (is (= {:name "(detached)" :oid oid :detached? false :unborn? false}
                 (current))))))))

(deftest resolve-rev
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [resolve-rev #(valid schema/ResolvedRev (git/resolve-rev (opts dir :rev %)))
          oid #(repo/sh dir "rev-parse" %)
          kind #(:kind (failure (fn [] (git/resolve-rev (opts dir :rev %)))))]
      (is (= :unknown-revision (kind "HEAD")))
      (repo/commit-file! dir "a file" "1" "one")
      (repo/sh dir "tag" "-a" "-m" "note" "v1")
      (are [rev type] (= {:oid (oid rev) :type type} (resolve-rev rev))
        "HEAD" :commit
        "main" :commit
        "v1" :tag
        "v1^{commit}" :commit
        "HEAD^{tree}" :tree
        "HEAD:a file" :blob)
      (is (= (oid "HEAD") (:oid (resolve-rev (subs (oid "HEAD") 0 8)))))
      (are [rev] (= :unknown-revision (kind rev))
        "nope" "HEAD~5" "main..v1" "HEAD:missing" "a b")
      (are [rev] (= :invalid-options (kind rev))
        "" "--batch-all-objects" "HEAD\nmain" "HEAD\n"))))

(deftest counts
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [count! #(git/count-commits (apply opts dir %&))
          compare! #(git/ahead-behind (apply opts dir %&))
          kind (fn [f & more] (:kind (failure #(f (apply opts dir more)))))]
      (is (= :unknown-revision (kind git/count-commits :rev "HEAD")) "no commits")
      (repo/commit-file! dir "a" "1" "one")
      (repo/commit-file! dir "a" "2" "two")
      (repo/sh dir "switch" "-q" "-c" "topic" "main~1")
      (repo/commit-file! dir "b" "1" "three")
      (repo/commit-file! dir "b" "2" "four")
      (repo/commit-file! dir "b" "3" "five")
      (is (= 2 (count! :rev "main")))
      (is (= 3 (count! :rev "main..topic")))
      (is (= 0 (count! :rev "topic..topic")))
      (is (= 4 (count! :rev "main...topic")))
      (is (= {:ahead 3 :behind 1} (compare! :rev "topic" :base "main")))
      (is (= {:ahead 1 :behind 3} (compare! :rev "main" :base "topic")))
      (is (= {:ahead 0 :behind 0} (compare! :rev "main" :base "main")))
      (are [k f more] (= k (apply kind f (mapcat identity more)))
        :unknown-revision git/count-commits {:rev "nope"}
        :unknown-revision git/ahead-behind {:rev "nope" :base "main"}
        :unknown-revision git/ahead-behind {:rev "main" :base "nope"}
        :invalid-options git/count-commits {}
        :invalid-options git/count-commits {:rev "--all"}
        :invalid-options git/ahead-behind {:rev "main"}
        :invalid-options git/ahead-behind {:rev "a..b" :base "main"}))))

(deftest log
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [log (fn [& more] (valid schema/Log (git/log (apply opts dir more))))
          subjects (comp #(mapv :subject %) log)]
      (testing "no commits"
        (is (= [] (log)))
        (is (= [] (log :all? true)))
        (is (= :unknown-revision
               (:kind (failure #(git/log (opts dir :rev "HEAD")))))))
      (repo/commit-file! dir "main" "1" "one ☃\n\nbody line\n\n# not a comment")
      (repo/commit-file! dir "b" "different content" "two")
      (testing "commit data"
        (is (= [{:oid (repo/sh dir "rev-parse" "HEAD~1")
                 :tree (repo/sh dir "rev-parse" "HEAD~1^{tree}")
                 :parents []
                 :author {:name "Ada Author" :email "ada@example.com"
                          :date "2024-01-02T03:04:05+02:00"}
                 :committer {:name "Cam Committer" :email "cam@example.com"
                             :date "2024-01-02T04:04:05+02:00"}
                 :subject "one ☃"
                 :message "one ☃\n\nbody line\n\n# not a comment"}]
               (log :rev "HEAD~1"))))
      (repo/sh dir "switch" "-q" "-c" "topic")
      (repo/sh dir "mv" "b" "c")
      (repo/sh dir "commit" "-q" "-m" "rename")
      (repo/sh dir "switch" "-q" "main")
      (repo/commit-file! dir "d" "1" "three")
      (repo/sh dir "merge" "-q" "--no-ff" "-m" "merge" "topic")
      (testing "selection"
        (is (= #{"merge" "three" "rename" "two" "one ☃"} (set (subjects))))
        (is (= 2 (count (:parents (first (log :limit 1))))))
        (is (= [] (log :limit 0)))
        (is (= ["three"] (subjects :first-parent? true :skip 1 :limit 1)))
        (is (= ["merge"] (subjects :merges :only)))
        (is (= ["merge" "three" "two" "one ☃"] (subjects :first-parent? true)))
        (is (= ["rename"] (subjects :rev "main^1..topic")))
        (is (= ["two"] (subjects :grep "^tw")))
        (is (= [] (log :author "Nobody")))
        (is (= [] (log :since "2025-01-01T00:00:00Z"))))
      (testing "paths"
        (is (= ["one ☃"] (subjects :paths ["main"])) "the path, not the branch")
        (is (= ["rename"] (subjects :paths ["c"])))
        (is (= ["rename" "two"] (subjects :paths ["c"] :follow? true)))
        (is (= [] (log :paths ["*"]))))
      (testing "an empty message"
        (repo/sh dir "commit" "-q" "--allow-empty" "--allow-empty-message" "-m" "")
        (is (= ["" ""] ((juxt :subject :message) (first (log :limit 1))))))
      (testing "user configuration does not change the form"
        (doseq [[k v] {"log.showSignature" "true" "log.decorate" "full"
                       "color.ui" "always" "format.pretty" "oneline"
                       "log.date" "relative" "i18n.logOutputEncoding" "latin1"
                       "log.showRoot" "true"}]
          (repo/sh dir "config" k v))
        (is (= ["one ☃"] (subjects :rev "main~4" :merges :none :limit 1))))
      (testing "a commit in another encoding"
        (repo/sh dir "config" "i18n.commitEncoding" "ISO-8859-1")
        (repo/write! dir "message" "x")
        (with-open [out (java.io.FileOutputStream. (str dir "/message"))]
          (.write out (.getBytes "caf\u00e9" "ISO-8859-1")))
        (repo/sh dir "commit" "-q" "--allow-empty" "-F" "message")
        (is (= "café" (:subject (first (log :limit 1)))))))))
