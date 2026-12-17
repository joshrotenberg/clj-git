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
      {} ["--no-follow" "--"]
      {:rev "a..b" :limit 0 :skip 2} ["--no-follow" "--max-count=0" "--skip=2" "a..b" "--"]
      {:all? true :follow? true :first-parent? true :merges :none :paths ["p"]}
      ["--follow" "--all" "--first-parent" "--no-merges" "--" ":(top,literal)p"]
      {:since "-x" :until "u" :author "--a" :grep "g h" :merges :only}
      ["--no-follow" "--merges" "--since=-x" "--until=u" "--author=--a" "--grep=g h" "--"])))

(deftest status
  (let [base ["--no-optional-locks" "status" "--porcelain=v2" "-z" "--branch"]]
    (are [opts expected] (= (into base expected) (args/status opts))
      {} ["--find-renames"]
      {:renames? false :untracked :all :ignored? true :paths ["a"]}
      ["--no-renames" "--untracked-files=all" "--ignored" "--" ":(top,literal)a"])))

(deftest diff-options
  (let [tail (fn [build opts] (vec (drop-while #(not (#{"--find-renames" "--no-renames"} %))
                                               (build opts))))]
    (are [opts expected] (= expected (tail args/changed-files opts))
      {} ["--find-renames" "-0" "--"]
      {:staged? true} ["--find-renames" "--cached" "--"]
      {:staged? true :from "a"} ["--find-renames" "--cached" "a" "--"]
      {:from "a" :renames? false} ["--no-renames" "a" "--"]
      {:from "a" :to "b" :merge-base? true :paths ["p"]}
      ["--find-renames" "--merge-base" "a" "b" "--" ":(top,literal)p"]))
  (are [opts path] (= path (first (args/diff-problem opts)))
    {} nil
    {:from "a" :to "b"} nil
    {:to "b"} [:to]
    {:staged? true :from "a" :to "b"} [:to]
    {:staged? true :merge-base? true} [:merge-base?])
  (is (some #{"--unified=3"} (args/diff {})))
  (is (some #{"--unified=0"} (args/patch {:context 0})))
  (is (not-any? #(re-find #"unified|patch" %) (args/changed-files {}))))
