(ns clj-git.stash-test
  "Cherry-pick and stash. Each test checks the repository with git itself, not
  only the result."
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(defn- kind-of [f dir]
  (fn [& more] (:kind (failure #(f (apply opts dir more))))))

(defn- status [dir]
  (repo/sh dir "status" "--porcelain"))

(defn- content [dir path]
  (slurp (io/file dir path)))

(deftest cherry-pick
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a" "1\n" "one")
    (repo/sh dir "switch" "-q" "-c" "topic")
    (repo/write! dir "b" "1\n")
    (repo/sh dir "add" "b")
    (repo/sh dir "-c" "user.name=x" "commit" "-q" "--author=Zoë <zoe@example.com>" "-m" "add b ☃\n\nbody")
    (repo/commit-file! dir "a" "2\n" "two")
    (repo/sh dir "switch" "-q" "main")
    (let [pick! #(valid schema/Commit (git/cherry-pick! (apply opts dir %&)))
          kind (kind-of git/cherry-pick! dir)
          head #(repo/sh dir "rev-parse" "HEAD")
          base (head)]
      (let [commit (pick! :rev "topic~1")]
        (is (= "add b ☃\n\nbody" (:message commit)))
        (is (= "Zoë" (get-in commit [:author :name])))
        (is (= [base] (:parents commit)))
        (is (= (:oid commit) (head))))
      (testing "changes that the branch has already"
        (let [before (head)]
          (is (= :nothing-to-commit (kind :rev "topic~1")))
          (is (.exists (io/file dir ".git/CHERRY_PICK_HEAD")))
          (is (nil? (git/abort-cherry-pick! (opts dir))))
          (is (not (.exists (io/file dir ".git/CHERRY_PICK_HEAD"))))
          (is (= before (head)))))
      (testing "the original id"
        (repo/sh dir "reset" "-q" "--hard" base)
        (is (str/includes? (:message (pick! :rev "topic~1" :record-origin? true))
                           (repo/sh dir "rev-parse" "topic~1"))))
      (testing "errors change nothing"
        (let [before (head)]
          (repo/write! dir "a" "dirty\n")
          (is (= :would-overwrite (kind :rev "topic")))
          (is (= "dirty\n" (content dir "a")))
          (repo/sh dir "restore" "a")
          (is (= :unknown-revision (kind :rev "nope")))
          (is (= :command-failed (:kind (failure #(git/abort-cherry-pick! (opts dir))))))
          (are [more] (= :invalid-options (apply kind (mapcat identity more)))
            {}
            {:rev "a..b"}
            {:rev "--abort"}
            {:rev "topic" :mainline 0})
          (is (= before (head)))
          (is (= "" (status dir)))))
      (testing "a conflict, aborted and then resolved"
        (repo/commit-file! dir "a" "3\n" "three")
        (let [before (head)]
          (is (= :conflict (kind :rev "topic")))
          (is (= ["a"] (map :path (:conflicted (git/status (opts dir))))))
          (is (= :conflict (kind :rev "topic")))
          (git/abort-cherry-pick! (opts dir))
          (is (= [before ""] [(head) (status dir)])))
        (is (= :conflict (kind :rev "topic")))
        (repo/write! dir "a" "both\n")
        (git/stage! (opts dir :paths ["a"]))
        (is (= "resolved" (:subject (git/commit! (opts dir :message "resolved")))))
        (is (not (.exists (io/file dir ".git/CHERRY_PICK_HEAD")))))
      (testing "a merge commit needs a parent number"
        (repo/sh dir "switch" "-q" "-c" "side" base)
        (repo/sh dir "merge" "-q" "--no-ff" "--no-edit" "topic~1")
        (repo/sh dir "switch" "-q" "--detach" base)
        (is (= :command-failed (kind :rev "side")))
        (pick! :rev "side" :mainline 1)
        (is (= "1\n" (content dir "b")))))))

(deftest stash
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [stash! #(valid [:maybe schema/Stash] (git/stash! (apply opts dir %&)))
          stashes #(valid schema/Stashes (git/stashes (opts dir)))
          pop! #(git/stash-pop! (apply opts dir %&))]
      (is (= [] (stashes)))
      (is (= :no-commits (:kind (failure #(git/stash! (opts dir))))))
      (repo/commit-file! dir "a" "1\n" "one")
      (repo/commit-file! dir "b" "1\n" "two")
      (is (nil? (stash!)) "nothing to save")
      (repo/write! dir "new" "untracked\n")
      (is (nil? (stash!)) "only untracked files")
      (testing "save and restore"
        (repo/write! dir "a" "2\n")
        (let [saved (stash! :message "--all ☃")]
          (is (= {:index 0 :subject "On main: --all ☃"} (select-keys saved [:index :subject])))
          (is (= (:oid saved) (repo/sh dir "rev-parse" "stash@{0}")))
          (is (= "?? new" (status dir)))
          (is (= [saved] (stashes)))
          (is (nil? (git/stash-apply! (opts dir))))
          (is (= "2\n" (content dir "a")))
          (is (= [saved] (stashes)))
          (repo/sh dir "restore" "a")
          (is (nil? (pop!)))
          (is (= "2\n" (content dir "a")))
          (is (= [] (stashes)))))
      (testing "untracked files, paths and the index"
        (repo/write! dir "b" "2\n")
        (stash! :paths ["b"])
        (is (= ["2\n" "1\n"] [(content dir "a") (content dir "b")]))
        (stash! :untracked? true)
        (is (= "" (status dir)))
        (is (= [0 1] (map :index (stashes))))
        (pop! :index 1)
        (is (= ["1\n" "2\n"] [(content dir "a") (content dir "b")]))
        (repo/sh dir "restore" "b")
        (pop!)
        (is (= ["2\n" "untracked\n"] [(content dir "a") (content dir "new")]))
        (repo/sh dir "add" "a")
        (stash! :keep-index? true)
        (is (= "M  a\n?? new" (status dir)))
        (repo/sh dir "reset" "-q" "--hard")
        (git/stash-apply! (opts dir :staged? true))
        (is (= "M  a\n?? new" (status dir)))
        (repo/sh dir "reset" "-q" "--hard")
        (pop!)
        (is (str/starts-with? (repo/sh dir "status" "--porcelain" "-z") "M a"))
        (repo/sh dir "reset" "-q" "--hard"))
      (testing "stash.index does not stage changes"
        (repo/write! dir "b" "2\n")
        (repo/sh dir "add" "b")
        (stash!)
        (is (nil? (git/stash-apply! (opts dir :env (assoc repo/env
                                                          "GIT_CONFIG_COUNT" "1"
                                                          "GIT_CONFIG_KEY_0" "stash.index"
                                                          "GIT_CONFIG_VALUE_0" "true")))))
        (is (= [[] ["b"]]
               (map #(map :path %) ((juxt :staged :unstaged) (git/status (opts dir))))))
        (repo/sh dir "reset" "-q" "--hard")
        (git/stash-drop! (opts dir :index 0)))
      (testing "errors keep the stash"
        (repo/write! dir "a" "2\n")
        (let [saved (stash! :untracked? true)
              kind (kind-of git/stash-pop! dir)]
          (repo/write! dir "a" "dirty\n")
          (is (= :would-overwrite (kind)))
          (is (= "dirty\n" (content dir "a")))
          (repo/sh dir "restore" "a")
          (repo/write! dir "new" "mine\n")
          (is (= :would-overwrite (kind)))
          (is (= "mine\n" (content dir "new")))
          (io/delete-file (io/file dir "new"))
          (repo/sh dir "reset" "-q" "--hard")
          (repo/commit-file! dir "a" "3\n" "three")
          (is (= :conflict (kind)))
          (is (str/includes? (content dir "a") "<<<<<<<"))
          (is (= :conflict (kind)))
          (repo/sh dir "reset" "-q" "--hard")
          (is (= :unknown-revision (kind :index 7)))
          (is (= [saved] (stashes)))))
      (testing "drop"
        (let [kind (kind-of git/stash-drop! dir)]
          (is (= :invalid-options (kind)))
          (is (= :unknown-revision (kind :index 1)))
          (is (nil? (git/stash-drop! (opts dir :index 0))))
          (is (= [] (stashes)))
          (is (= :unknown-revision (kind :index 0)))
          (is (= :unknown-revision (:kind (failure #(pop!)))))))
      (is (= :path-not-found (:kind (failure #(stash! :paths ["missing"])))))
      (are [f more] (= :invalid-options (:kind (failure #(f (merge (opts dir) more)))))
        git/stash! {:paths []}
        git/stash! {:message ""}
        git/stash-pop! {:index -1}
        git/stash-apply! {:index "0"}))))
