(ns clj-git.worktree-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(deftest work-trees
  (with-temp-dir [dir]
    (let [main (str (io/file dir "main"))
          at #(str (io/file dir %))
          add! #(valid schema/Worktree (git/add-worktree! (apply opts main %&)))
          add-kind (fn [& more] (:kind (failure #(git/add-worktree! (apply opts main more)))))
          remove-kind (fn [path] (:kind (failure #(git/remove-worktree! (opts main :path path)))))
          paths #(set (map :path (git/worktrees (opts main))))]
      (.mkdir (io/file main))
      (repo/init! main)
      (repo/write! main ".gitignore" "*.log\n")
      (repo/commit-file! main "a" "1\n" "one")
      (repo/commit-file! main "a" "2\n" "two")
      (repo/sh main "branch" "topic")
      (testing "add"
        (is (= {:path (at "w ☃1") :branch "topic" :detached? false :main? false}
               (select-keys (add! :path "../w ☃1" :branch "topic")
                            [:path :branch :detached? :main?])))
        (let [tree (add! :path (at "sub/w2") :new-branch "new" :from "main~1")]
          (is (= "new" (:branch tree)))
          (is (= (repo/sh main "rev-parse" "main~1") (:oid tree)))
          (is (= "1\n" (slurp (io/file (:path tree) "a")))))
        (is (true? (:detached? (add! :path "../w3" :detach "main"))))
        (is (= #{main (at "w ☃1") (at "sub/w2") (at "w3")} (paths))))
      (testing "errors add nothing"
        (repo/sh main "update-ref" "refs/remotes/origin/theirs" "main")
        (repo/sh main "remote" "add" "origin" "x")
        (let [before [(paths) (repo/sh main "for-each-ref")]]
          (is (= :branch-in-use (add-kind :path "../x" :branch "topic")))
          (is (= :already-exists (add-kind :path "../x" :new-branch "topic")))
          (is (= :already-exists (add-kind :path "../w3" :detach "main")))
          (is (= :unknown-revision (add-kind :path "../x" :branch "theirs")))
          (is (= :unknown-revision (add-kind :path "../x" :detach "nope")))
          (are [more] (= :invalid-options (apply add-kind (mapcat identity more)))
            {:path "../x"}
            {:branch "topic"}
            {:path "--force" :branch "topic"}
            {:path "../x" :branch "topic" :detach "main"}
            {:path "../x" :branch "topic" :from "main"})
          (is (= before [(paths) (repo/sh main "for-each-ref")]))
          (is (not (.exists (io/file dir "x"))))))
      (testing "remove"
        (repo/write! (at "w3") "new" "x")
        (is (= :would-overwrite (remove-kind "../w3")))
        (io/delete-file (io/file (at "w3") "new"))
        (repo/write! (at "w3") "a" "changed")
        (is (= :would-overwrite (remove-kind "../w3")))
        (is (= "changed" (slurp (io/file (at "w3") "a"))))
        (repo/sh (at "w3") "restore" "a")
        (repo/sh main "worktree" "lock" "../w3")
        (is (= :locked (remove-kind "../w3")))
        (repo/sh main "worktree" "unlock" "../w3")
        (is (= :path-not-found (remove-kind "../nope")))
        (is (= :command-failed (remove-kind main)))
        (is (contains? (paths) (at "w3")))
        (repo/write! (at "w3") "build.log" "ignored")
        (is (nil? (git/remove-worktree! (opts main :path "../w3"))))
        (is (nil? (git/remove-worktree! (opts main :path (at "sub/w2")))))
        (is (not (.exists (io/file (at "w3")))))
        (is (= #{main (at "w ☃1")} (paths)))
        (is (str/includes? (repo/sh main "branch") "new"))))))
