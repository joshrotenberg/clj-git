(ns clj-git.status-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(defn- status [dir & {:as opts}]
  (valid schema/Status (git/status (merge {:cwd dir :env repo/env} opts))))

(deftest branch-states
  (with-temp-dir [dir]
    (let [origin (str dir "/origin.git")
          work (str dir "/work")
          branch #(:branch (status work))]
      (.mkdirs (io/file work))
      (repo/init! work)
      (testing "empty repository"
        (is (= {:branch {:name "main" :oid nil :detached? false :unborn? true
                         :upstream nil :ahead nil :behind nil}
                :staged [] :unstaged [] :untracked [] :conflicted [] :clean? true}
               (status work))))
      (repo/commit-file! work "a" "1" "one")
      (let [one (repo/sh work "rev-parse" "HEAD")]
        (testing "no upstream"
          (is (= {:name "main" :oid one :detached? false :unborn? false
                  :upstream nil :ahead nil :behind nil}
                 (branch))))
        (testing "ahead of and behind the upstream"
          (repo/sh dir "init" "-q" "--bare" origin)
          (repo/commit-file! work "a" "2" "two")
          (repo/sh work "remote" "add" "origin" origin)
          (repo/sh work "push" "-q" "-u" "origin" "main")
          (repo/sh work "reset" "-q" "--hard" one)
          (repo/commit-file! work "b" "1" "three")
          (repo/commit-file! work "b" "2" "four")
          (is (= {:upstream "origin/main" :ahead 2 :behind 1}
                 (select-keys (branch) [:upstream :ahead :behind]))))
        (testing "upstream branch is gone"
          (repo/sh work "update-ref" "-d" "refs/remotes/origin/main")
          (is (= {:upstream "origin/main" :ahead nil :behind nil}
                 (select-keys (branch) [:upstream :ahead :behind]))))
        (testing "detached"
          (repo/sh work "checkout" "-q" "--detach" one)
          (is (= {:name nil :oid one :detached? true :unborn? false
                  :upstream nil :ahead nil :behind nil}
                 (branch))))))))

(deftest changes
  (with-temp-dir [dir]
    (repo/init! dir)
    (doseq [f ["both" "staged" "unstaged" "gone" "type"]]
      (repo/write! dir f "1\n"))
    (repo/write! dir "old name" "1\n2\n3\n4\n5\n")
    (repo/write! dir ".gitignore" "ignored\n")
    (repo/sh dir "add" "-A")
    (repo/sh dir "commit" "-q" "-m" "base")
    (doseq [f ["both" "staged"]] (repo/write! dir f "2\n"))
    (repo/sh dir "add" "both" "staged")
    (doseq [f ["both" "unstaged"]] (repo/write! dir f "3\n"))
    (repo/sh dir "mv" "old name" "new ☃ name")
    (repo/sh dir "rm" "-q" "gone")
    (io/delete-file (io/file dir "type"))
    (repo/sh dir "config" "core.symlinks" "true")
    (java.nio.file.Files/createSymbolicLink
     (.toPath (io/file dir "type")) (.toPath (io/file "both"))
     (make-array java.nio.file.attribute.FileAttribute 0))
    (repo/write! dir "intent" "x")
    (repo/sh dir "add" "-N" "intent")
    (repo/write! dir "new/a" "x")
    (repo/write! dir "ignored" "x")
    (let [expected {:staged [{:path "both" :status :modified}
                             {:path "gone" :status :deleted}
                             {:path "new ☃ name" :status :renamed
                              :orig-path "old name" :similarity 100}
                             {:path "staged" :status :modified}]
                    :unstaged [{:path "both" :status :modified}
                               {:path "intent" :status :added}
                               {:path "type" :status :type-changed}
                               {:path "unstaged" :status :modified}]
                    :untracked [{:path "new/" :status :untracked}]
                    :conflicted []
                    :clean? false}]
      (is (= expected (dissoc (status dir) :branch)))
      (testing "user configuration does not change the form"
        (doseq [[k v] {"status.renames" "false" "status.relativePaths" "true"
                       "status.showStash" "true" "status.short" "true"
                       "color.status" "always" "core.quotePath" "true"
                       "status.branch" "false"}]
          (repo/sh dir "config" k v))
        (is (= expected (dissoc (status (str dir "/new")) :branch)))))
    (testing "options"
      (is (= [{:path "new/a" :status :untracked}]
             (:untracked (status dir :untracked :all))))
      (is (= [] (:untracked (status dir :untracked :no))))
      (is (= [{:path "ignored" :status :ignored}]
             (:ignored (status dir :ignored? true))))
      (is (= [] (:ignored (status dir :ignored? true :paths ["both"]))))
      (is (= #{["old name" :deleted] ["new ☃ name" :added]}
             (set (keep (fn [{:keys [path status]}]
                          (when (str/includes? path "name") [path status]))
                        (:staged (status dir :renames? false)))))))
    (testing "paths start at the top of the work tree, or are absolute"
      (doseq [path ["both" (str dir "/both")]]
        (let [s (status (str dir "/new") :paths [path])]
          (is (= [["both"] ["both"] []]
                 (map #(map :path (% s)) [:staged :unstaged :untracked]))))))))

(deftest conflicts
  (with-temp-dir [dir]
    (repo/init! dir)
    (doseq [f ["edit" "theirs-deletes" "ours-deletes"]] (repo/write! dir f "base\n"))
    (repo/sh dir "add" "-A")
    (repo/sh dir "commit" "-q" "-m" "base")
    (repo/sh dir "switch" "-q" "-c" "other")
    (repo/sh dir "rm" "-q" "theirs-deletes")
    (doseq [f ["edit" "ours-deletes" "add"]] (repo/write! dir f "theirs\n"))
    (repo/sh dir "add" "-A")
    (repo/sh dir "commit" "-q" "-m" "theirs")
    (repo/sh dir "switch" "-q" "main")
    (repo/sh dir "rm" "-q" "ours-deletes")
    (doseq [f ["edit" "theirs-deletes" "add"]] (repo/write! dir f "ours\n"))
    (repo/sh dir "add" "-A")
    (repo/sh dir "commit" "-q" "-m" "ours")
    (git/exec {:cwd dir :env repo/env :args ["merge" "other"] :check? false})
    (is (= {:staged [] :unstaged [] :untracked [] :clean? false
            :conflicted [{:path "add" :status :both-added}
                         {:path "edit" :status :both-modified}
                         {:path "ours-deletes" :status :deleted-by-us}
                         {:path "theirs-deletes" :status :deleted-by-them}]}
           (dissoc (status dir) :branch)))))

(deftest unusual-names
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [names ["-dash" " lead" "trail " "new\nline" "tab\there" "quote\"'"
                 "star*" ":(glob)x" "日本" "back\\slash"]]
      (doseq [n names] (repo/write! dir n "x"))
      (is (= (set names) (set (map :path (:untracked (status dir))))))
      (testing "reported paths work as options"
        (doseq [n names]
          (is (= [n] (map :path (:untracked (status dir :paths [n]))))))))))

(deftest failures
  (with-temp-dir [dir]
    (repo/sh dir "init" "-q" "--bare" ".")
    (is (= :no-work-tree (:kind (failure #(git/status {:cwd dir :env repo/env})))))
    (is (= :invalid-options (:kind (failure #(git/status {:cwd dir :paths []})))))
    (is (= :invalid-options (:kind (failure #(git/status {:cwd dir :paths "a"})))))
    (is (= :invalid-options (:kind (failure #(git/status {:cwd dir :paths ["a\u0000"]})))))))
