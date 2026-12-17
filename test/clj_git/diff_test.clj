(ns clj-git.diff-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(defn- text [& lines] (str (str/join "\n" lines) "\n"))

(defn- changed [& args]
  (valid schema/ChangedFiles (git/changed-files (apply opts args))))

(defn- diff [& args]
  (valid schema/Diff (git/diff (apply opts args))))

(deftest every-kind-of-change
  (with-temp-dir [dir]
    (let [odd "new\t\"n\"\n☃"]
      (repo/init! dir)
      (testing "staged files before the first commit"
        (repo/write! dir "mod" (apply text (range 1 31)))
        (repo/sh dir "add" "mod")
        (is (= [{:path "mod" :status :added :old-mode nil :new-mode "100644"
                 :binary? false :additions 30 :deletions 0}]
               (changed dir :staged? true)))
        (is (= :unknown-revision (:kind (failure #(git/diff (opts dir :from "HEAD")))))))
      (repo/write! dir "old name" (apply text (range 1 11)))
      (repo/write! dir "binary" "x\u0000y")
      (doseq [f ["type" "mode" "deleted"]] (repo/write! dir f (text f)))
      (repo/write! dir "no newline" "a\nb")
      (repo/sh dir "add" "-A")
      (repo/sh dir "commit" "-q" "-m" "base")
      (is (= [] (changed dir) (changed dir :staged? true) (diff dir)))
      (is (= "" (git/patch (opts dir))))
      (is (= {:files 0 :additions 0 :deletions 0}
             (valid schema/DiffStat (git/diff-stat (opts dir)))))

      (repo/write! dir "mod" (apply text (concat [1 2 "three"] (range 4 25) (range 26 31))))
      (repo/sh dir "mv" "old name" odd)
      (repo/write! dir odd (apply text (range 1 12)))
      (repo/write! dir "binary" "x\u0000z")
      (io/delete-file (io/file dir "type"))
      (Files/createSymbolicLink (.toPath (io/file dir "type")) (.toPath (io/file "mod"))
                                (make-array FileAttribute 0))
      (.setExecutable (io/file dir "mode") true)
      (io/delete-file (io/file dir "deleted"))
      (repo/write! dir "no newline" "a\nc")
      (repo/write! dir "empty" "")
      (repo/sh dir "add" "-A")
      (let [files (changed dir :staged? true)
            detailed (diff dir :staged? true)
            by-path (into {} (map (juxt :path identity)) detailed)]
        (testing "files"
          (is (= #{{:path "binary" :status :modified :old-mode "100644" :new-mode "100644"
                    :binary? true :additions nil :deletions nil}
                   {:path "deleted" :status :deleted :old-mode "100644" :new-mode nil
                    :binary? false :additions 0 :deletions 1}
                   {:path "empty" :status :added :old-mode nil :new-mode "100644"
                    :binary? false :additions 0 :deletions 0}
                   {:path "mod" :status :modified :old-mode "100644" :new-mode "100644"
                    :binary? false :additions 1 :deletions 2}
                   {:path "mode" :status :modified :old-mode "100644" :new-mode "100755"
                    :binary? false :additions 0 :deletions 0}
                   {:path odd :orig-path "old name" :status :renamed :similarity 87
                    :old-mode "100644" :new-mode "100644"
                    :binary? false :additions 1 :deletions 0}
                   {:path "no newline" :status :modified :old-mode "100644" :new-mode "100644"
                    :binary? false :additions 1 :deletions 1}
                   {:path "type" :status :type-changed :old-mode "100644" :new-mode "120000"
                    :binary? false :additions 1 :deletions 1}}
                 (set files))))
        (is (= files (map #(dissoc % :hunks) detailed)))
        (is (= {:files 8 :additions 4 :deletions 5}
               (git/diff-stat (opts dir :staged? true))))
        (testing "hunks"
          (is (= [{:old-start 2 :old-lines 3 :new-start 2 :new-lines 3 :section ""
                   :lines [[:context "2"] [:deleted "3"] [:added "three"] [:context "4"]]
                   :old-no-newline? false :new-no-newline? false}
                  {:old-start 24 :old-lines 3 :new-start 24 :new-lines 2 :section ""
                   :lines [[:context "24"] [:deleted "25"] [:context "26"]]
                   :old-no-newline? false :new-no-newline? false}]
                 (map #(assoc % :section "")
                      (:hunks (first (diff dir :staged? true :context 1 :paths ["mod"]))))))
          (is (= [{:old-start 1 :old-lines 2 :new-start 1 :new-lines 2 :section ""
                   :lines [[:context "a"] [:deleted "b"] [:added "c"]]
                   :old-no-newline? true :new-no-newline? true}]
                 (:hunks (by-path "no newline"))))
          (is (= [[[:deleted "type"]] [[:added "mod"]]]
                 (map :lines (:hunks (by-path "type")))))
          (is (= [[] [] []] (map (comp :hunks by-path) ["binary" "mode" "empty"]))))
        (testing "user configuration does not change the result"
          (doseq [[k v] {"diff.noprefix" "true" "diff.mnemonicPrefix" "true"
                         "diff.renames" "false" "diff.relative" "true"
                         "diff.external" "false" "color.ui" "always"
                         "diff.context" "9" "diff.interHunkContext" "50"
                         "diff.suppressBlankEmpty" "true" "core.quotePath" "false"}]
            (repo/sh dir "config" k v))
          (.mkdir (io/file dir "sub"))
          (is (= detailed (diff (str dir "/sub") :staged? true))))
        (testing "the patch applies"
          (let [patch (git/patch (opts dir :staged? true))
                tree (repo/sh dir "write-tree")]
            (repo/sh dir "reset" "-q" "--hard")
            (git/exec (opts dir :args ["apply" "--index" "-"] :in patch))
            (is (= tree (repo/sh dir "write-tree")))))
        (testing "renames are optional"
          (is (= {"old name" :deleted odd :added}
                 (select-keys (into {} (map (juxt :path :status))
                                    (changed dir :staged? true :renames? false))
                              ["old name" odd]))))))))

(deftest what-is-compared
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a" "1\n" "one")
    (repo/sh dir "switch" "-q" "-c" "topic")
    (repo/commit-file! dir "topic" "t\n" "topic")
    (repo/sh dir "switch" "-q" "main")
    (repo/commit-file! dir "main" "m\n" "main")
    (repo/write! dir "staged" "s\n")
    (repo/sh dir "add" "staged")
    (repo/write! dir "a" "2\n")
    (repo/write! dir "untracked" "u\n")
    (are [selection expected] (= expected
                                 (into {} (map (juxt :path :status))
                                       (changed dir selection)))
      {} {"a" :modified}
      {:staged? true} {"staged" :added}
      {:staged? true :from "HEAD~1"} {"staged" :added "main" :added}
      {:from "HEAD"} {"a" :modified "staged" :added}
      {:from "main" :to "topic"} {"main" :deleted "topic" :added}
      {:from "main" :to "topic" :merge-base? true} {"topic" :added}
      {:from "HEAD" :paths ["a"]} {"a" :modified})
    (testing "a path that is also a branch"
      (is (= ["main"] (map :path (changed dir :from "main~1" :to "main" :paths ["main"])))))
    (are [selection] (= :invalid-options
                        (:kind (failure #(git/diff (opts dir selection)))))
      {:to "main"}
      {:staged? true :from "a" :to "b"}
      {:merge-base? true}
      {:from "main..topic"}
      {:from "^main"}
      {:from "main^!"}
      {:from "main^-1"}
      {:from "--output=x"}
      {:paths []})
    (is (= :invalid-options (:kind (failure #(git/changed-files (opts dir :context 1))))))))

(deftest conflicts
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a" "base\n" "base")
    (repo/commit-file! dir "b" "base\n" "b")
    (repo/sh dir "switch" "-q" "-c" "other")
    (repo/commit-file! dir "a" "theirs\n" "theirs")
    (repo/sh dir "switch" "-q" "main")
    (repo/commit-file! dir "a" "ours\n" "ours")
    (git/exec (opts dir :args ["merge" "other"] :check? false))
    (repo/write! dir "b" "edit\n")
    (doseq [[selection expected] {{} [["a" :unmerged []] ["b" :modified 1]]
                                  {:staged? true} [["a" :unmerged []]]}]
      (is (= expected
             (map (fn [{:keys [path status hunks]}]
                    [path status (if (seq hunks) (count hunks) hunks)])
                  (diff dir selection))))
      (is (= (map first expected) (map :path (changed dir selection)))))
    (testing "conflict markers show against a revision"
      (is (some #{[:added "<<<<<<< HEAD"]}
                (mapcat :lines (:hunks (first (diff dir :from "HEAD")))))))))

(defn- apply-hunks
  "The new lines that result from applying `hunks` to `old` lines."
  [old hunks]
  (loop [position 0 result [] [hunk & more] hunks]
    (if hunk
      ;; A hunk without old lines starts after the line it names.
      (let [start (cond-> (:old-start hunk) (pos? (:old-lines hunk)) dec)]
        (recur (+ start (:old-lines hunk))
               (-> result
                   (into (subvec old position start))
                   (into (for [[kind text] (:lines hunk) :when (not= :deleted kind)] text)))
               more))
      (into result (subvec old position)))))

(deftest hunks-describe-the-change
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [line (gen/elements ["" " " "a" "b" "c" "-x" "+x" "\\ No newline at end of file"
                              "@@ -1 +1 @@" "diff --git a/f b/f" "☃" "a\r"])
          lines (gen/vector line 1 12)
          result (tc/quick-check
                  40
                  (prop/for-all [old lines new lines context (gen/choose 0 3)]
                                (repo/write! dir "f" (apply text old))
                                (repo/sh dir "add" "f")
                                (repo/write! dir "f" (apply text new))
                                (= new (apply-hunks old (:hunks (first (git/diff (opts dir :context context))))))))]
      (is (:pass? result) (pr-str (:shrunk result))))))
