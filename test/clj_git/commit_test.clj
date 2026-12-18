(ns clj-git.commit-test
  "Operations that change a repository. Each test checks the repository with git
  itself, not only the result."
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(defn- staged [dir]
  (set (remove str/blank? (str/split (repo/sh dir "diff" "--cached" "--name-only" "-z")
                                     #"\u0000"))))

(defn- commits [dir]
  (parse-long (repo/sh dir "rev-list" "--all" "--count")))

(deftest init
  (with-temp-dir [dir]
    (let [init! #(valid schema/Init (git/init! (apply opts dir %&)))]
      (testing "a relative path that does not exist"
        (let [result (init! :path "new/a b ☃" :initial-branch "trunk")]
          (is (= {:root (str dir "/new/a b ☃") :bare? false :created? true}
                 (select-keys result [:root :bare? :created?])))
          (is (= "trunk" (repo/sh (:root result) "symbolic-ref" "--short" "HEAD")))))
      (testing "an existing repository"
        (let [root (str dir "/new/a b ☃")]
          (repo/commit-file! root "a" "1" "one")
          (is (false? (:created? (init! :path root))))
          (is (= "one" (repo/sh root "log" "--format=%s")))
          (is (= "" (repo/sh root "status" "--porcelain")))))
      (testing "a bare repository with a name that looks like an option"
        (is (= {:root nil :bare? true :git-dir (str dir "/--bare")}
               (select-keys (init! :path "--bare" :bare? true) [:root :bare? :git-dir]))))
      (testing "errors"
        (repo/write! dir "file" "x")
        (are [kind more] (= kind (:kind (failure #(git/init! (merge (opts dir) more)))))
          :invalid-options {}
          :invalid-options {:path ""}
          :invalid-options {:path "x" :initial-branch "--bare"}
          :command-failed {:path "x" :initial-branch "a..b"}
          :command-failed {:path "file"})
        (is (= "x" (slurp (io/file dir "file"))))))))

(deftest stage-and-unstage
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [odd "sub/new\nline ☃ *"]
      (doseq [path ["a" "b" "*" odd]]
        (repo/write! dir path "1\n"))
      (repo/write! dir ".gitignore" "*.log\n")
      (repo/write! dir "x.log" "1\n")
      (let [cwd (str dir "/sub")
            stage! #(git/stage! (apply opts cwd %&))
            unstage! #(git/unstage! (apply opts cwd %&))]
        (testing "before the first commit, with literal names"
          (is (nil? (stage! :paths ["*"])))
          (is (= #{"*"} (staged dir)))
          (stage! :paths [odd (str dir "/a")])
          (is (= #{"*" "a" odd} (staged dir)))
          (is (nil? (unstage! :paths ["*"])))
          (is (= #{"a" odd} (staged dir)))
          (unstage! :all? true)
          (is (= #{} (staged dir)))
          (is (.exists (io/file dir "a"))))
        (testing "everything, from a subdirectory"
          (stage! :all? true)
          (is (= #{"a" "b" "*" odd ".gitignore"} (staged dir))))
        (repo/sh dir "commit" "-q" "-m" "one")
        (testing "a deletion, and a directory"
          (io/delete-file (io/file dir "a"))
          (repo/write! dir odd "2\n")
          (stage! :paths ["a" "sub"])
          (is (= #{"a" odd} (staged dir)))
          (unstage! :paths ["a" "b"])
          (is (= #{odd} (staged dir)))
          (is (not (.exists (io/file dir "a")))))
        (unstage! :all? true)
        (testing "a missing path stages nothing"
          (is (= :path-not-found (:kind (failure #(stage! :paths ["sub" "missing\nx"])))))
          (is (= #{} (staged dir))))
        (testing "an ignored path stages the others"
          (is (= :path-ignored (:kind (failure #(stage! :paths ["x.log" "sub"])))))
          (is (= #{odd} (staged dir))))
        (testing "invalid selections run nothing"
          (doseq [f [git/stage! git/unstage!]]
            (are [more] (= :invalid-options (:kind (failure #(f (merge (opts dir) more)))))
              {}
              {:paths []}
              {:paths ["a"] :all? true}
              {:all? false}
              {:paths "a"}))
          (is (= #{odd} (staged dir))))
        (testing "a locked index"
          (repo/write! dir ".git/index.lock" "")
          (is (= :locked (:kind (failure #(stage! :all? true)))))
          (is (.exists (io/file dir ".git/index.lock"))))))))

(deftest commit
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [commit! #(valid schema/Commit (git/commit! (apply opts dir %&)))
          kind (fn [& more] (:kind (failure #(git/commit! (apply opts dir more)))))]
      (is (= :nothing-to-commit (kind :message "x")))
      (is (= :no-commits (kind :amend? true)))
      (repo/write! dir "a" "1\n")
      (is (= :nothing-to-commit (kind :message "only untracked files")))
      (repo/sh dir "add" "a")
      (testing "the message is data"
        (let [message "-m \"$(touch x)\" ☃\n\n# not a comment\n  indented\n--amend"
              result (commit! :message (str "\n" message "\n\n"))]
          (is (= message (:message result)))
          (is (= message (repo/sh dir "log" "--format=%B")))
          (is (= [] (:parents result)))
          (is (= "Ada Author" (get-in result [:author :name])))
          (is (= (:oid result) (repo/sh dir "rev-parse" "HEAD")))
          (is (= "a" (repo/sh dir "ls-tree" "--name-only" "HEAD")))))
      (is (= :nothing-to-commit (kind :message "again")))
      (repo/write! dir "a" "2\n")
      (is (= :nothing-to-commit (kind :message "not staged")))
      (is (= 1 (commits dir)))
      (testing "amend"
        (let [before (first (git/log (opts dir)))
              amended (commit! :amend? true :message "new message")]
          (is (= "new message" (:subject amended)))
          (is (not= (:oid before) (:oid amended)))
          (repo/sh dir "add" "a")
          (is (= "new message" (:subject (commit! :amend? true))))
          (is (= "2" (repo/sh dir "show" "HEAD:a")))
          (is (= "1" (repo/sh dir "rev-list" "--count" "HEAD")))))
      (testing "an empty commit needs an option"
        (is (= "empty" (:subject (commit! :allow-empty? true :message "empty")))))
      (testing "only some paths"
        (let [odd "sub/b ☃ *"]
          (repo/write! dir odd "1\n")
          (repo/write! dir "c" "1\n")
          (repo/sh dir "add" "--" odd "c")
          (repo/write! dir "a" "3\n")
          (repo/write! dir "c" "2\n")
          (let [result (commit! :message "paths" :paths [odd (str dir "/a")])]
            (is (= "paths" (:subject result)))
            (is (= ["a" odd] (str/split (repo/sh dir "diff-tree" "--no-commit-id"
                                                 "--name-only" "-r" "-z" "HEAD")
                                        #"\u0000"))
                "only the paths are in the commit")
            (is (= "3" (repo/sh dir "show" "HEAD:a")) "from the work tree, not the index")
            (is (= #{"c"} (staged dir)) "other staged changes stay staged")
            (is (= "1" (repo/sh dir "show" ":c"))))
          (testing "a deletion"
            (io/delete-file (io/file dir odd))
            (commit! :message "delete" :paths [odd])
            (is (= "" (repo/sh dir "ls-tree" "--name-only" "HEAD" "--" "sub"))))
          (testing "a path that git does not know"
            (repo/write! dir "untracked" "1\n")
            (let [head (repo/sh dir "rev-parse" "HEAD")]
              (is (= :path-not-found (kind :message "x" :paths ["untracked"])))
              (is (= head (repo/sh dir "rev-parse" "HEAD")))))
          (repo/sh dir "commit" "-q" "-m" "c")))
      (testing "user configuration does not change the message"
        (repo/sh dir "config" "commit.cleanup" "strip")
        (repo/sh dir "config" "i18n.commitEncoding" "ISO-8859-1")
        (let [message "é ☃\n\n# kept"]
          (is (= message (:message (commit! :allow-empty? true :message message))))
          (is (= message (repo/sh dir "log" "-1" "--format=%B")))))
      (testing "a hook stops the commit"
        (let [hook (io/file dir ".git/hooks/pre-commit")
              head (repo/sh dir "rev-parse" "HEAD")]
          (repo/write! dir ".git/hooks/pre-commit" "#!/bin/sh\necho no >&2\nexit 1\n")
          (.setExecutable hook true)
          (is (= {:kind :command-failed :message "no"}
                 (select-keys (failure #(git/commit! (opts dir :allow-empty? true :message "x")))
                              [:kind :message])))
          (is (= head (repo/sh dir "rev-parse" "HEAD")))
          (io/delete-file hook)))
      (testing "no identity"
        (repo/sh dir "config" "user.useConfigOnly" "true")
        (is (= :no-identity
               (kind :allow-empty? true :message "x"
                     :env (assoc repo/env "GIT_AUTHOR_NAME" "" "GIT_AUTHOR_EMAIL" ""
                                 "GIT_COMMITTER_NAME" "" "GIT_COMMITTER_EMAIL" "")))))
      (testing "invalid options"
        (are [more] (= :invalid-options
                       (:kind (failure #(git/commit! (merge (opts dir) more)))))
          {}
          {:message ""}
          {:message " \n\t"}
          {:message "a\u0000b"}
          {:message "x" :amend true})))))

(deftest conflicts
  (with-temp-dir [dir]
    (repo/init! dir)
    (repo/commit-file! dir "a" "1\n" "one")
    (repo/sh dir "switch" "-q" "-c" "topic")
    (repo/commit-file! dir "a" "2\n" "two")
    (repo/sh dir "switch" "-q" "main")
    (repo/commit-file! dir "a" "3\n" "three")
    (is (thrown? Exception (repo/sh dir "merge" "topic")))
    (is (= :conflict (:kind (failure #(git/commit! (opts dir :message "x"))))))
    (testing "unstaging everything does not end the merge"
      (git/unstage! (opts dir :all? true))
      (is (.exists (io/file dir ".git/MERGE_HEAD")))
      (is (str/includes? (slurp (io/file dir "a")) "<<<<<<<")))
    (repo/write! dir "a" "4\n")
    (git/stage! (opts dir :paths ["a"]))
    (is (= :operation-in-progress
           (:kind (failure #(git/commit! (opts dir :message "x" :paths ["a"]))))))
    (is (.exists (io/file dir ".git/MERGE_HEAD")))
    (is (= 2 (count (:parents (git/commit! (opts dir :message "merge"))))))
    (is (not (.exists (io/file dir ".git/MERGE_HEAD"))))))
