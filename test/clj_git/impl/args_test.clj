(ns clj-git.impl.args-test
  (:require [clj-git.impl.args :as args]
            [clojure.test :refer [are deftest is]]))

(deftest pathspecs
  (is (nil? (args/pathspecs nil)))
  (is (= ["--" ":(top,literal)-x" ":(top,literal)*.clj" ":(literal)/w/a"]
         (args/pathspecs ["-x" "*.clj" "/w/a"]))))

(deftest log
  (let [args #(vec (drop 5 (args/log %)))]
    (is (= ["log" "-z"] (take 2 (args/log {}))))
    (are [opts expected] (= expected (args opts))
      {} ["--"]
      {:rev "a..b" :limit 0 :skip 2} ["--max-count=0" "--skip=2" "a..b" "--"]
      {:all? true :follow? true :first-parent? true :merges :none :paths ["p"]}
      ["--all" "--follow" "--first-parent" "--no-merges" "--" ":(top,literal)p"]
      {:since "-x" :until "u" :author "--a" :grep "g h" :merges :only}
      ["--merges" "--since=-x" "--until=u" "--author=--a" "--grep=g h" "--"])))

(deftest status
  (let [base ["--no-optional-locks" "status" "--porcelain=v2" "-z" "--branch"]]
    (are [opts expected] (= (into base expected) (args/status opts))
      {} ["--find-renames"]
      {:renames? false :untracked :all :ignored? true :paths ["a"]}
      ["--no-renames" "--untracked-files=all" "--ignored" "--" ":(top,literal)a"])))
