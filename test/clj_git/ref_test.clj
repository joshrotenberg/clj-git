(ns clj-git.ref-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]))

(deftest branches
  (with-temp-dir [dir]
    (let [origin (str dir "/origin.git")
          work (str dir "/work")
          linked (str dir "/linked ☃")
          branches (fn [& {:as more}]
                     (valid schema/Branches
                            (git/branches (merge {:cwd work :env repo/env} more))))
          named (fn [name] (first (filter #(= name (:name %)) (branches :scope :all))))]
      (.mkdirs (io/file work))
      (repo/init! work)
      (is (= [] (branches)) "a branch without commits is not listed")
      (repo/commit-file! work "a" "1" "one")
      (repo/sh dir "init" "-q" "--bare" "-b" "main" origin)
      (repo/sh work "remote" "add" "origin" origin)
      (repo/sh work "push" "-q" "-u" "origin" "main")
      (repo/sh work "remote" "set-head" "origin" "main")
      (let [one (repo/sh work "rev-parse" "HEAD")]
        (testing "equal to the upstream"
          (is (= [{:name "main" :ref "refs/heads/main" :remote? false :oid one
                   :current? true :upstream "origin/main" :ahead 0 :behind 0
                   :worktree work}]
                 (branches))))
        (testing "remote-tracking branches"
          (is (= [{:name "origin/HEAD" :ref "refs/remotes/origin/HEAD" :remote? true
                   :oid one :current? false :upstream nil :ahead nil :behind nil
                   :worktree nil :symref "refs/remotes/origin/main"}
                  {:name "origin/main" :ref "refs/remotes/origin/main" :remote? true
                   :oid one :current? false :upstream nil :ahead nil :behind nil
                   :worktree nil}]
                 (branches :scope :remote))))
        (repo/commit-file! work "a" "2" "two")
        (repo/sh work "branch" "--track" "behind/ahead" "main")
        (repo/sh work "worktree" "add" "-q" linked "behind/ahead")
        (repo/commit-file! linked "b" "1" "three")
        (repo/commit-file! work "a" "3" "four")
        (repo/commit-file! work "a" "4" "five")
        (is (= {:ahead 3 :behind 0} (select-keys (named "main") [:ahead :behind])))
        (testing "a local upstream, in a linked work tree"
          (is (= {:upstream "main" :ahead 1 :behind 2 :worktree linked :current? false}
                 (select-keys (named "behind/ahead")
                              [:upstream :ahead :behind :worktree :current?]))))
        (testing "an upstream that is gone"
          (repo/sh work "update-ref" "-d" "refs/remotes/origin/main")
          (is (= {:upstream "origin/main" :ahead nil :behind nil}
                 (select-keys (named "main") [:upstream :ahead :behind])))))
      (is (= :invalid-options (:kind (failure #(git/branches {:scope "all"}))))))))

(deftest tags
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [tags #(valid schema/Tags (git/tags {:cwd dir :env repo/env}))]
      (is (= [] (tags)))
      (repo/commit-file! dir "a" "1" "the commit")
      (repo/sh dir "tag" "light")
      (repo/sh dir "tag" "-a" "-m" "release ☃\n\nbody" "v1")
      (repo/sh dir "tag" "v1-blob" "HEAD:a")
      (let [head (repo/sh dir "rev-parse" "HEAD")
            blob (repo/sh dir "rev-parse" "HEAD:a")]
        (is (= [{:name "light" :ref "refs/tags/light" :oid head :annotated? false
                 :target {:oid head :type :commit} :tagger nil :subject nil}
                {:name "v1" :ref "refs/tags/v1" :oid (repo/sh dir "rev-parse" "v1")
                 :annotated? true :target {:oid head :type :commit}
                 :tagger {:name "Cam Committer" :email "cam@example.com"
                          :date "2024-01-02T04:04:05+02:00"}
                 :subject "release ☃"}
                {:name "v1-blob" :ref "refs/tags/v1-blob" :oid blob :annotated? false
                 :target {:oid blob :type :blob} :tagger nil :subject nil}]
               (tags)))))))
