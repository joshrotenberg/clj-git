(ns clj-git.examples-test
  "The programs in `examples`, on temporary repositories."
  (:require [babashka.process :as p]
            [clj-git.core :as git]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [merge-preview]
            [release-notes]))

(defn- run-script [script & args]
  (edn/read-string (:out (apply p/shell {:out :string :extra-env repo/env}
                                "bb" (str "examples/" script) args))))

(deftest release-notes
  (with-temp-dir [dir]
    (let [opts {:cwd dir :env repo/env}
          summary (fn [notes]
                    (update notes :changes update-vals
                            (partial mapv #(dissoc % :oid :type))))]
      (repo/init! dir)
      (repo/commit-file! dir "a" "1" "feat: first")
      (testing "no release"
        (is (= {:since [] :changes {:feat [{:subject "first" :breaking? false}]}}
               (summary (release-notes/notes opts)))))
      (git/create-tag! (assoc opts :name "v1.0" :message "1.0"))
      (git/create-tag! (assoc opts :name "stable"))
      (testing "nothing new"
        (is (= {:since ["stable" "v1.0"] :changes {}} (release-notes/notes opts))))
      (repo/commit-file! dir "a" "2" "fix(api)!: second")
      (repo/commit-file! dir "a" "3" "Third ☃")
      (repo/commit-file! dir "a" "4" "feat: fourth\n\nBREAKING CHANGE: all of it")
      (let [notes (release-notes/notes opts)]
        (is (= {:since ["stable" "v1.0"]
                :changes {:fix [{:subject "second" :scope "api" :breaking? true}]
                          :other [{:subject "Third ☃" :breaking? false}]
                          :feat [{:subject "fourth" :breaking? true}]}}
               (summary notes)))
        (testing "from a shell"
          (is (= notes (run-script "release_notes.clj" dir)))))
      (testing "a commit that is older than the release and was merged after it"
        (let [old (assoc-in opts [:env "GIT_COMMITTER_DATE"] "2020-01-01T00:00:00Z")]
          (git/switch! (assoc opts :detach "v1.0"))
          (git/create-branch! (assoc opts :name "side"))
          (git/switch! (assoc opts :branch "side"))
          (repo/write! dir "b" "b")
          (git/stage! (assoc opts :all? true))
          (git/commit! (assoc old :message "docs: old"))
          (git/switch! (assoc opts :branch "main"))
          (git/merge! (assoc opts :rev "side"))
          (is (= ["old"] (map :subject (:docs (:changes (release-notes/notes opts)))))))))))

(defn- refs-and-trees [dir]
  [(repo/sh dir "for-each-ref") (repo/sh dir "rev-parse" "HEAD")
   (repo/sh dir "status" "--porcelain") (repo/sh dir "worktree" "list")])

(deftest merge-preview
  (with-temp-dir [dir]
    (let [preview #(merge-preview/preview {:cwd dir :env repo/env :into %1 :rev %2})]
      (repo/init! dir)
      (repo/commit-file! dir "a" "1\n" "one")
      (repo/sh dir "branch" "old")
      (repo/sh dir "switch" "-q" "-c" "clean")
      (repo/commit-file! dir "b" "b\n" "b")
      (repo/sh dir "switch" "-q" "-c" "clash" "main")
      (repo/commit-file! dir "a" "theirs\n" "theirs")
      (repo/sh dir "switch" "-q" "main")
      (repo/commit-file! dir "a" "ours\n" "ours")
      (repo/write! dir "a" "not committed\n")
      (let [before (refs-and-trees dir)]
        (is (= {:result :merged
                :files [{:path "b" :status :added :additions 1 :deletions 0}]}
               (preview "main" "clean")))
        (is (= {:result :fast-forward
                :files [{:path "b" :status :added :additions 1 :deletions 0}]}
               (preview "old" "clean")))
        (is (= {:result :up-to-date :files []} (preview "main" "old")))
        (is (= {:result :conflict :files [{:path "a" :status :both-modified}]}
               (preview "main" "clash")
               (run-script "merge_preview.clj" dir "main" "clash")))
        (testing "errors of the library pass through"
          (is (= :unknown-revision
                 (try (preview "main" "nope")
                      (catch Exception e (:kind (git/error-data e)))))))
        (testing "a merge that fails without a conflict is cleaned up too"
          (let [hook (io/file dir ".git/hooks/pre-merge-commit")]
            (io/make-parents hook)
            (spit hook "#!/bin/sh\nexit 1\n")
            (.setExecutable hook true)
            (is (= [:merge! :command-failed]
                   (try (preview "main" "clean")
                        (catch Exception e ((juxt :op :kind) (git/error-data e))))))
            (io/delete-file hook)))
        (testing "nothing changed"
          (is (= before (refs-and-trees dir))))))))
