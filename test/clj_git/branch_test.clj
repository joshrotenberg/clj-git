(ns clj-git.branch-test
  "Creating and switching branches, tags, and merges. Each test checks the
  repository with git itself, not only the result."
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(defn- rev [dir name]
  (repo/sh dir "rev-parse" name))

(defn- kind-of [f dir]
  (fn [& more] (:kind (failure #(f (apply opts dir more))))))

(deftest create-branch
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [create! #(valid schema/Branch (git/create-branch! (apply opts dir %&)))
          kind (kind-of git/create-branch! dir)]
      (is (= :unknown-revision (kind :name "x")) "no commits")
      (repo/commit-file! dir "a" "1" "one")
      (repo/commit-file! dir "a" "2" "two")
      (is (= {:name "feat/☃" :oid (rev dir "main") :current? false :upstream nil}
             (select-keys (create! :name "feat/☃") [:name :oid :current? :upstream])))
      (is (= (rev dir "main~1") (:oid (create! :name "old" :from "main~1"))))
      (is (= "main" (:upstream (create! :name "tracks" :from "main" :track? true))))
      (repo/sh dir "update-ref" "refs/remotes/origin/main" "main~1")
      (repo/sh dir "remote" "add" "origin" "/nowhere")
      (is (= "origin/main" (:upstream (create! :name "r1" :from "origin/main"))))
      (is (nil? (:upstream (create! :name "r2" :from "origin/main" :track? false))))
      (testing "errors change nothing"
        (let [before (repo/sh dir "for-each-ref")]
          (are [kind* more] (= kind* (apply kind (mapcat identity more)))
            :already-exists {:name "old" :from "main"}
            :unknown-revision {:name "y" :from "nope"}
            :command-failed {:name "a..b"}
            :command-failed {:name "old/x"}
            :invalid-options {}
            :invalid-options {:name "--list"}
            :invalid-options {:name "x y"}
            :invalid-options {:name "x" :from "--all"}
            :invalid-options {:name "x" :force? true})
          (is (= before (repo/sh dir "for-each-ref")))
          (is (= "main" (repo/sh dir "symbolic-ref" "--short" "HEAD"))))))))

(deftest delete-branch
  (with-temp-dir [root]
    (let [dir (str root "/work")
          _ (do (.mkdirs (io/file dir)) (repo/init! dir) (repo/commit-file! dir "a" "1" "one"))
          delete! #(git/delete-branch! (apply opts dir %&))
          kind (kind-of git/delete-branch! dir)
          heads #(repo/sh dir "for-each-ref" "--format=%(refname:short)" "refs/heads")]
      (repo/sh dir "branch" "merged")
      (repo/sh dir "branch" "feat/☃")
      (repo/sh dir "switch" "-q" "-c" "ahead")
      (repo/commit-file! dir "b" "1" "two")
      (repo/sh dir "switch" "-q" "main")
      (testing "a merged branch"
        (is (nil? (delete! :name "merged")))
        (is (nil? (delete! :name "feat/☃"))))
      (testing "errors change nothing"
        (let [before (repo/sh dir "for-each-ref")]
          (are [kind* more] (= kind* (apply kind (mapcat identity more)))
            :not-merged {:name "ahead"}
            :branch-in-use {:name "main"}
            :unknown-revision {:name "nope"}
            :invalid-options {}
            :invalid-options {:name "-D"}
            :invalid-options {:name "@{-1}" :force? true}
            :invalid-options {:name "x" :force? "yes"})
          (is (= before (repo/sh dir "for-each-ref")))))
      (testing "a branch in another work tree"
        (repo/sh dir "worktree" "add" "-q" (str root "/linked") "ahead")
        (is (= :branch-in-use (kind :name "ahead" :force? true)))
        (repo/sh dir "worktree" "remove" (str root "/linked")))
      (testing "force deletes a branch that is not merged"
        (let [oid (rev dir "ahead")]
          (is (nil? (delete! :name "ahead" :force? true)))
          (is (= "main" (heads)))
          (is (= "commit" (repo/sh dir "cat-file" "-t" oid)) "the commits stay"))))))

(deftest switch
  (with-temp-dir [dir]
    (let [work (str dir "/work")
          switch! #(valid schema/CurrentBranch (git/switch! (apply opts work %&)))
          kind (kind-of git/switch! work)
          head #(repo/sh work "rev-parse" "--abbrev-ref" "HEAD")]
      (.mkdirs (io/file work))
      (repo/init! work)
      (repo/commit-file! work "a" "1\n" "one")
      (repo/sh work "branch" "old")
      (repo/sh work "branch" "used")
      (repo/commit-file! work "a" "2\n" "two")
      (repo/sh work "tag" "v1")
      (is (= {:name "old" :oid (rev work "old") :detached? false :unborn? false}
             (switch! :branch "old")))
      (is (= "1\n" (slurp (io/file work "a"))))
      (is (= {:name nil :oid (rev work "v1") :detached? true :unborn? false}
             (switch! :detach "v1")))
      (switch! :branch "main")
      (testing "local changes that git can keep"
        (repo/write! work "new" "kept")
        (switch! :branch "old")
        (is (= "kept" (slurp (io/file work "new"))))
        (switch! :branch "main"))
      (testing "errors change nothing"
        (repo/write! work "a" "dirty\n")
        (is (= :would-overwrite (kind :branch "old")))
        (is (= "dirty\n" (slurp (io/file work "a"))))
        (repo/sh work "restore" "a")
        (repo/sh work "worktree" "add" "-q" (str dir "/linked") "used")
        (repo/sh work "update-ref" "refs/remotes/origin/remote-only" "main")
        (are [kind* more] (= kind* (apply kind (mapcat identity more)))
          :branch-in-use {:branch "used"}
          :unknown-revision {:branch "nope"}
          :unknown-revision {:branch "remote-only"}
          :unknown-revision {:detach "nope"}
          :invalid-options {}
          :invalid-options {:branch "old" :detach "v1"}
          :invalid-options {:branch "-"}
          :invalid-options {:detach "a..b"})
        (is (= "main" (head))))
      (testing "an untracked file in the way"
        (repo/sh work "switch" "-q" "-c" "adds")
        (repo/commit-file! work "extra" "tracked" "extra")
        (switch! :branch "main")
        (repo/write! work "extra" "mine")
        (is (= :would-overwrite (kind :branch "adds")))
        (is (= "mine" (slurp (io/file work "extra"))))))))

(deftest create-tag
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [create! #(valid schema/Tag (git/create-tag! (apply opts dir %&)))
          kind (kind-of git/create-tag! dir)]
      (is (= :unknown-revision (kind :name "v0")) "no commits")
      (repo/commit-file! dir "a" "1" "one")
      (repo/commit-file! dir "a" "2" "two")
      (is (= {:name "v1" :annotated? false :target {:oid (rev dir "HEAD") :type :commit}}
             (select-keys (create! :name "v1") [:name :annotated? :target])))
      (let [message "Release ☃\n\n# kept\n-d"
            tag (create! :name "v0.9" :rev "HEAD~1" :message message)]
        (is (= {:annotated? true :subject "Release ☃"
                :target {:oid (rev dir "HEAD~1") :type :commit}}
               (select-keys tag [:annotated? :subject :target])))
        (is (= message (repo/sh dir "for-each-ref" "--format=%(contents)" "refs/tags/v0.9"))))
      (testing "configuration to sign does not open an editor"
        (repo/sh dir "config" "tag.gpgSign" "true")
        (is (false? (:annotated? (create! :name "unsigned"))))
        (repo/sh dir "config" "tag.gpgSign" "false"))
      (let [before (repo/sh dir "for-each-ref")]
        (are [kind* more] (= kind* (apply kind (mapcat identity more)))
          :already-exists {:name "v1" :rev "HEAD~1"}
          :already-exists {:name "v1" :message "x"}
          :unknown-revision {:name "v2" :rev "nope"}
          :command-failed {:name "a..b"}
          :invalid-options {:name "-d"}
          :invalid-options {:name "v2" :message " "})
        (is (= before (repo/sh dir "for-each-ref")))))))

(deftest merge-revisions
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a" "1\n" "one")
    (repo/sh dir "switch" "-q" "-c" "topic")
    (repo/commit-file! dir "b" "1\n" "two")
    (repo/sh dir "switch" "-q" "main")
    (let [merge! #(valid schema/Merge (git/merge! (apply opts dir %&)))
          kind (kind-of git/merge! dir)
          base (rev dir "main")
          reset! #(repo/sh dir "reset" "-q" "--hard" base)]
      (is (= [:up-to-date base]
             ((juxt :result (comp :oid :commit)) (merge! :rev "main"))))
      (is (= [:fast-forward (rev dir "topic")]
             ((juxt :result (comp :oid :commit)) (merge! :rev "topic"))))
      (reset!)
      (testing "a merge commit with a message"
        (let [{:keys [result commit]} (merge! :rev "topic" :fast-forward :never
                                              :message "-x ☃\n\n# kept")]
          (is (= :merged result))
          (is (= "-x ☃\n\n# kept" (:message commit)))
          (is (= [base (rev dir "topic")] (:parents commit)))
          (is (= (:oid commit) (rev dir "main")))))
      (reset!)
      (testing "configuration applies only where an option is missing"
        (repo/sh dir "config" "merge.ff" "false")
        (repo/sh dir "config" "branch.main.mergeOptions" "--squash --no-commit")
        (is (= :merged (:result (merge! :rev "topic"))))
        (reset!)
        (is (= :fast-forward (:result (merge! :rev "topic" :fast-forward :allow))))
        (reset!)
        (repo/sh dir "config" "--unset" "branch.main.mergeOptions")
        (repo/sh dir "config" "--unset" "merge.ff"))
      (testing "errors change nothing"
        (repo/commit-file! dir "b" "other\n" "three")
        (let [head (rev dir "main")]
          (is (= :not-fast-forward (kind :rev "topic" :fast-forward :only)))
          (is (= :unknown-revision (kind :rev "nope")))
          (is (= :invalid-options (kind)))
          (is (= :invalid-options (kind :rev "topic" :fast-forward true)))
          (repo/write! dir "b" "dirty\n")
          (is (= :would-overwrite (kind :rev "topic")))
          (is (= "dirty\n" (slurp (io/file dir "b"))))
          (repo/sh dir "restore" "b")
          (testing "a conflict, and going back"
            (is (= {:kind :conflict
                    :message "Automatic merge failed; fix conflicts and then commit the result."}
                   (select-keys (failure #(git/merge! (opts dir :rev "topic")))
                                [:kind :message])))
            (is (= ["b"] (map :path (:conflicted (git/status (opts dir))))))
            (is (= :conflict (kind :rev "topic")))
            (is (= :operation-in-progress (:kind (failure #(git/switch! (opts dir :branch "topic"))))))
            (is (nil? (git/abort-merge! (opts dir))))
            (is (= "" (repo/sh dir "status" "--porcelain")))
            (is (= head (rev dir "main")))
            (is (= "other\n" (slurp (io/file dir "b"))))
            (is (= :command-failed (:kind (failure #(git/abort-merge! (opts dir)))))))))
      (testing "a conflict, resolved"
        (is (= :conflict (kind :rev "topic")))
        (repo/write! dir "b" "both\n")
        (git/stage! (opts dir :paths ["b"]))
        (is (= :operation-in-progress (kind :rev "topic")))
        (is (= 2 (count (:parents (git/commit! (opts dir :message "resolved")))))))
      (testing "a branch without commits"
        (repo/sh dir "switch" "-q" "--orphan" "empty")
        (is (= :fast-forward (:result (merge! :rev "topic"))))
        (is (= (rev dir "topic") (rev dir "empty")))
        (is (str/blank? (repo/sh dir "status" "--porcelain")))))))
