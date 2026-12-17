(ns clj-git.impl.args-test
  (:require [clj-git.impl.args :as args]
            [clojure.test :refer [are deftest is]]))

(deftest pathspecs
  (is (nil? (args/pathspecs nil)))
  (is (= ["--" ":(top,literal)-x" ":(top,literal)*.clj" ":(literal)/w/a"]
         (args/pathspecs ["-x" "*.clj" "/w/a"]))))

(deftest status
  (let [base ["--no-optional-locks" "status" "--porcelain=v2" "-z" "--branch"]]
    (are [opts expected] (= (into base expected) (args/status opts))
      {} ["--find-renames"]
      {:renames? false :untracked :all :ignored? true :paths ["a"]}
      ["--no-renames" "--untracked-files=all" "--ignored" "--" ":(top,literal)a"])))
