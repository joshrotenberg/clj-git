(ns clj-git.core-test
  (:require [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [malli.core :as m]))

(defn- failure
  "The error data from calling `f`, checked against the error contract."
  [f]
  (let [data (try (f) nil (catch Exception e (git/error-data e)))]
    (is (some? data) "expected a library error")
    (is (m/validate schema/ErrorData data) (pr-str (m/explain schema/ErrorData data)))
    (is (= data (edn/read-string (pr-str data))) "error data is EDN")
    data))

(defn- valid [schema value]
  (is (m/validate schema value) (pr-str (m/explain schema value)))
  (is (= value (edn/read-string (pr-str value))))
  value)

(deftest exec
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [opts {:cwd dir :env repo/env}]
      (testing "arguments are not interpreted by a shell"
        (let [arg "a b; $(touch pwned) '\"☃"]
          (is (= {:args ["rev-parse" "--sq-quote" arg] :exit 0 :err ""}
                 (dissoc (valid schema/ExecResult
                                (git/exec (assoc opts :args ["rev-parse" "--sq-quote" arg])))
                         :out)))
          (is (not (.exists (io/file dir "pwned"))))))
      (testing "standard input and output are UTF-8"
        (let [oid (:out (git/exec (assoc opts :args ["hash-object" "-w" "--stdin"]
                                         :in "snow ☃\n")))]
          (is (= "snow ☃\n"
                 (:out (git/exec (assoc opts :args ["cat-file" "blob" (subs oid 0 40)])))))))
      (testing "failures throw unless :check? is false"
        (let [args ["rev-parse" "--verify" "nope"]]
          (is (= {:type :clj-git/error :kind :unknown-revision :op :exec
                  :exit 128 :cwd dir :args args}
                 (select-keys (failure #(git/exec (assoc opts :args args)))
                              [:type :kind :op :exit :cwd :args])))
          (is (= 128 (:exit (git/exec (assoc opts :args args :check? false))))))))))

(deftest process-errors
  (with-temp-dir [dir]
    (testing "options are checked before git runs"
      (is (= :invalid-options (:kind (failure #(git/exec {:cwd dir})))))
      (is (= [{:path [:cdw] :problem :unknown-key}]
             (:problems (failure #(git/repository {:cdw dir}))))))
    (testing "missing directory"
      (is (= :invalid-cwd
             (:kind (failure #(git/repository {:cwd (str dir "/missing")}))))))
    (testing "missing program"
      (is (= :program-not-found
             (:kind (failure #(git/repository {:cwd dir :program "no-such-git"}))))))
    (testing "timeout"
      (is (= {:kind :timeout :timeout-ms 200}
             (select-keys (failure #(git/exec {:cwd dir :program "sleep"
                                               :args ["5"] :timeout-ms 200}))
                          [:kind :timeout-ms]))))
    (testing "error-data ignores other exceptions"
      (is (nil? (git/error-data (ex-info "x" {:type :other}))))
      (is (nil? (git/error-data (Exception. "x")))))))

(deftest repository
  (with-temp-dir [dir]
    (let [main (str dir "/main")
          linked (str dir "/linked tree")
          bare (str dir "/bare.git")
          at (fn [cwd] (valid schema/Repository
                              (git/repository {:cwd cwd :env repo/env})))]
      (.mkdirs (io/file main "sub" "deep"))
      (repo/init! main)
      (repo/sh dir "init" "-q" "--bare" bare)
      (testing "no repository"
        (is (= :not-a-repository
               (:kind (failure #(git/repository {:cwd dir :env repo/env})))))
        (is (nil? (git/discover {:cwd dir :env repo/env}))))
      (testing "empty repository, from a subdirectory"
        (is (= {:root main :git-dir (str main "/.git")
                :common-dir (str main "/.git") :bare? false
                :linked-worktree? false :object-format :sha1}
               (at (str main "/sub/deep"))
               (git/discover {:cwd main :env repo/env}))))
      (testing "bare repository and git directory have no root"
        (is (= {:root nil :git-dir bare :common-dir bare :bare? true
                :linked-worktree? false :object-format :sha1}
               (at bare)))
        (is (= {:root nil :bare? false}
               (select-keys (at (str main "/.git")) [:root :bare?]))))
      (testing "linked work tree"
        (repo/commit-file! main "a" "a" "first")
        (repo/sh main "worktree" "add" "-q" "-b" "linked" linked)
        (is (= {:root linked :common-dir (str main "/.git") :linked-worktree? true}
               (select-keys (at linked) [:root :common-dir :linked-worktree?]))))
      (testing "other errors are not reported as a missing repository"
        (is (= :program-not-found
               (:kind (failure #(git/discover {:cwd main :program "no-such-git"})))))))))
