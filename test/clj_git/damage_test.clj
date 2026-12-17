(ns clj-git.damage-test
  "Operations with damaged output from git. Each operation runs once on a real
  repository while its output is recorded. Then it runs again on the recorded
  output with one change in it. The result must be an error of the library or
  data that matches the contract, and never an exception from a parser."
  (:require [clj-git.core :as git]
            [clj-git.impl.process :as process]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.test :refer [are deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [malli.core :as m]))

(defn- build!
  "A repository with something to report for every operation."
  [dir]
  (let [main (str (io/file dir "main"))
        remote (str (io/file dir "o.git"))]
    (.mkdir (io/file main))
    (repo/init! main)
    (repo/write! main "dir/b ☃" (apply str (map #(str "line " % "\n") (range 30))))
    (repo/write! main "bin" "\u0000\u0001")
    (repo/commit-file! main "a" "1\n2\n3\n" "one\n\nbody")
    (repo/commit-file! main "gone" "x\n" "two")
    (repo/sh dir "clone" "-q" "--bare" main remote)
    (repo/sh main "remote" "add" "origin" remote)
    (repo/sh main "fetch" "-q" "origin")
    (repo/sh main "branch" "-q" "-u" "origin/main")
    (repo/sh main "tag" "light")
    (repo/sh main "tag" "-a" "-m" "a tag" "v1")
    (repo/sh main "switch" "-q" "-c" "topic" "HEAD~1")
    (repo/commit-file! main "t" "t\n" "topic")
    (repo/sh main "switch" "-q" "main")
    (repo/sh main "merge" "-q" "--no-edit" "topic")
    (repo/sh main "worktree" "add" "-q" "../linked" "topic")
    (repo/sh main "worktree" "lock" "--reason" "why" "../linked")
    (repo/write! main "a" "stash\n")
    (repo/sh main "stash" "push" "-q" "-m" "saved")
    (repo/sh main "mv" "dir/b ☃" "moved")
    (repo/sh main "rm" "-q" "gone")
    (repo/write! main "a" "1\nchanged\n3")
    (repo/write! main "bin" "\u0000\u0002")
    (repo/write! main "new" "x")
    main))

(defn- operations
  "The order matters, because the last ones change the repository."
  [dir]
  [[#'git/repository {}]
   [#'git/discover {}]
   [#'git/status {:ignored? true}]
   [#'git/resolve-rev {:rev "HEAD"}]
   [#'git/current-branch {}]
   [#'git/log {}]
   [#'git/changed-files {:from "HEAD"}]
   [#'git/diff-stat {:from "HEAD"}]
   [#'git/diff {:from "HEAD"}]
   [#'git/show {:rev "HEAD"}]
   [#'git/show-file {:rev "HEAD" :path "a"}]
   [#'git/branches {}]
   [#'git/tags {}]
   [#'git/worktrees {}]
   [#'git/remotes {}]
   [#'git/config {}]
   [#'git/stashes {}]
   [#'git/init! {:path (str (io/file dir "fresh"))}]
   [#'git/push! {:remote "origin" :refspecs ["main" "topic"]}]
   [#'git/fetch! {:remote "origin" :refspecs ["topic:refs/heads/copy"]}]
   [#'git/create-branch! {:name "another"}]
   [#'git/create-tag! {:name "v2" :message "x"}]
   [#'git/add-worktree! {:path "../third" :detach "main"}]
   [#'git/stash! {:message "again"}]
   [#'git/merge! {:rev "topic"}]
   [#'git/pull! {:remote "origin" :branch "main"}]])

(defn- record
  "Run `f` and return the results of its git processes."
  [f opts]
  (let [results (atom [])
        run process/run]
    (with-redefs [process/run (fn [op opts]
                                (let [result (run op opts)]
                                  (swap! results conj result)
                                  result))]
      (f opts))
    @results))

(defn- replay
  "Call `f` with recorded results in place of processes. Returns its value, or
  the data of its error. Other exceptions are thrown."
  [f opts results]
  (let [remaining (atom results)]
    (with-redefs [process/run (fn [_ _]
                                (let [[result] @remaining]
                                  (swap! remaining rest)
                                  (or result {:args [] :exit 0 :out "" :err ""})))]
      (try {:value (f opts)}
           (catch Exception e
             (if-let [data (git/error-data e)]
               {:error data}
               (throw e)))))))

(def ^:private damage-gen
  (gen/tuple (gen/elements [:truncate :delete :duplicate :insert :replace])
             (gen/choose 0 1000000)
             (gen/choose 0 40)
             (gen/elements ["\u0000" "\n" " " "\t" "0" "-" "@@ -1 +1 @@" "2 R. " "1" ":" "x" ""])))

(defn- damage [s [kind position length text]]
  (let [start (if (= "" s) 0 (mod position (inc (count s))))
        end (min (count s) (+ start length))]
    (case kind
      :truncate (subs s 0 start)
      :delete (str (subs s 0 start) (subs s end))
      :duplicate (str (subs s 0 end) (subs s start))
      :insert (str (subs s 0 start) text (subs s start))
      :replace (str (subs s 0 start) text (subs s end)))))

(deftest damaged-output
  (with-temp-dir [dir]
    (let [main (build! dir)]
      (doseq [[v more] (operations dir)
              :let [opts (merge {:cwd main :env repo/env} more)
                    results (record v opts)
                    [_ _ output] (:malli/schema (meta v))
                    valid? (m/validator output)
                    valid-error? (m/validator schema/ErrorData)
                    ;; Some output is bytes, which no parser reads.
                    textual (vec (keep-indexed #(when (string? (:out %2)) %1) results))]]
        (testing (:name (meta v))
          (is (seq textual))
          (is (valid? (:value (replay v opts results))) "the recording itself")
          (let [result
                (tc/quick-check
                 300
                 (prop/for-all [n (gen/elements textual)
                                change damage-gen]
                               (let [{:keys [error value]}
                                     (replay v opts (update-in results [n :out] damage change))]
                                 (if error (valid-error? error) (valid? value)))))]
            (is (:pass? result)
                (when-let [{:keys [smallest result]} (:shrunk result)]
                  (let [[n change] smallest]
                    (pr-str change (get-in results [n :out])
                            (damage (get-in results [n :out]) change)
                            (if (instance? Throwable result) (str result) result)))))))))))

(deftest unusual-output-is-not-damage
  (with-temp-dir [dir]
    (let [main (str (io/file dir "main"))
          remote (str (io/file dir "o.git"))
          opts {:cwd main :env repo/env}
          ;; Java does not match these characters with a dot.
          name "x\u2028y\u0085z"]
      (.mkdir (io/file main))
      (repo/init! main)
      (repo/commit-file! main "a" "1\n" "one")
      (repo/sh main "branch" name)
      (repo/sh dir "clone" "-q" "--bare" main remote)
      (repo/sh main "remote" "add" "origin" remote)
      (repo/sh main "remote" "add" "odd" (str "/" name))
      (repo/sh main "config" (str "section." name ".key") "v")
      (testing "names with line separators"
        (is (= ["main" name] (map :name (git/branches opts))))
        (is (= #{(str "refs/remotes/origin/" name) "refs/remotes/origin/main"}
               (set (map :ref (git/fetch! (assoc opts :remote "origin"))))))
        (is (= [:up-to-date]
               (map :result (git/push! (assoc opts :remote "origin" :refspecs [name])))))
        (is (= (str "/" name)
               (:fetch-url (first (filter #(= "odd" (:name %)) (git/remotes opts))))))
        (is (some #(= (str "section." name ".key") (:key %)) (git/config opts))))
      (testing "a submodule commit that is not in the repository"
        (repo/sh main "update-index" "--add" "--cacheinfo"
                 (str "160000," (apply str (repeat 40 "1")) ",sub"))
        (repo/sh main "commit" "-qm" "sub")
        (are [f more kind] (= kind (try (f (merge opts more))
                                        (catch Exception e (:kind (git/error-data e)))))
          git/resolve-rev {:rev "HEAD:sub"} :unknown-revision
          git/resolve-rev {:rev "HEAD:sub^{tree}"} :unknown-revision
          git/show-file {:rev "HEAD" :path "sub"} :path-not-found
          git/show-file {:rev "HEAD:sub" :path "a"} :unknown-revision)))))
