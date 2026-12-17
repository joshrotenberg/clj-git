(ns clj-git.setup-test
  "Work trees, remotes and configuration."
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- opts [dir] {:cwd dir :env repo/env})

(deftest worktrees
  (with-temp-dir [dir]
    (let [main (str dir "/main")
          path #(str dir "/" %)
          list-from (fn [cwd] (valid schema/Worktrees (git/worktrees (opts cwd))))
          plain {:main? false :bare? false :detached? false :locked? false
                 :prunable? false}]
      (.mkdirs (io/file main))
      (repo/init! main)
      (is (= [(assoc plain :path main :main? true :oid nil :branch "main")]
             (list-from main))
          "before the first commit")
      (repo/commit-file! main "a" "1" "one")
      (let [oid (repo/sh main "rev-parse" "HEAD")]
        (repo/sh main "worktree" "add" "-q" "-b" "feat/x" (path "new\nline ☃"))
        (repo/sh main "worktree" "add" "-q" "--detach" (path "detached"))
        (repo/sh main "worktree" "lock" (path "detached"))
        (repo/sh main "worktree" "add" "-q" "-b" "locked" (path "locked"))
        (repo/sh main "worktree" "lock" "--reason" "on a\nusb disk" (path "locked"))
        (repo/sh main "worktree" "add" "-q" "-b" "gone" (path "gone"))
        (repo/delete-tree (path "gone"))
        (let [items (list-from main)
              by-path (into {} (map (juxt :path #(dissoc % :path))) items)]
          (is (= 5 (count items)))
          (is (= main (:path (first items))))
          (is (= items (list-from (path "detached"))) "from a linked work tree")
          (are [p expected] (= (merge plain {:oid oid} expected) (by-path p))
            main {:main? true :branch "main"}
            (path "new\nline ☃") {:branch "feat/x"}
            (path "detached") {:branch nil :detached? true :locked? true :lock-reason nil}
            (path "locked") {:branch "locked" :locked? true :lock-reason "on a\nusb disk"})
          (is (:prunable? (by-path (path "gone"))))
          (is (string? (:prunable-reason (by-path (path "gone")))))))
      (testing "a bare repository"
        (repo/sh dir "clone" "-q" "--bare" main (path "bare.git"))
        (is (= [(assoc plain :path (path "bare.git") :main? true :bare? true
                       :oid nil :branch nil)]
               (list-from (path "bare.git")))))
      (is (= :not-a-repository (:kind (failure #(git/worktrees (opts dir)))))))))

(deftest remotes
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [remotes #(valid schema/Remotes (git/remotes (opts dir)))]
      (is (= [] (remotes)))
      (repo/sh dir "remote" "add" "origin" "https://user:sekrit@example.com/a (b).git")
      (repo/sh dir "remote" "add" "up/stream" "gh:a/b")
      (repo/sh dir "config" "url.https://example.com/.insteadOf" "gh:")
      (repo/sh dir "remote" "set-url" "--add" "--push" "up/stream" "ssh://git@one/x")
      (repo/sh dir "remote" "set-url" "--add" "--push" "up/stream" "ssh://git:sekrit@two/x")
      (repo/sh dir "config" "remote.origin.promisor" "true")
      (repo/sh dir "config" "remote.origin.partialCloneFilter" "blob:none")
      (repo/sh dir "config" "remote.no-url.prune" "true")
      (is (= #{{:name "origin"
                :fetch-url "https://REDACTED@example.com/a (b).git"
                :push-urls ["https://REDACTED@example.com/a (b).git"]}
               {:name "up/stream"
                :fetch-url "https://example.com/a/b"
                :push-urls ["ssh://git@one/x" "ssh://git:REDACTED@two/x"]}
               {:name "no-url" :fetch-url nil :push-urls []}}
             (set (remotes)))))))

(deftest config
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [global (str dir "/global")
          base {:cwd dir :env (assoc repo/env "GIT_CONFIG_GLOBAL" global)}
          config (fn [& {:as more}] (valid schema/Config (git/config (merge base more))))
          values (fn [key] (mapv :value (config :key key)))]
      (repo/write! dir "global"
                   (str "[user]\n\tname = Global ☃\n[x]\n\tflag\n\tempty =\n"
                        "[http \"https://example.com/\"]\n"
                        "\textraheader = AUTHORIZATION: basic sekrit\n"))
      (repo/sh dir "config" "user.name" "Local")
      (repo/sh dir "config" "branch.Feat.x.note" "a\nb = c")
      (is (= [{:key "user.name" :value "Global ☃" :scope :global :origin (str "file:" global)}
              {:key "user.name" :value "Local" :scope :local :origin "file:.git/config"}]
             (config :key "user.name")))
      (testing "no value is not the same as an empty value or a missing key"
        (is (= [nil] (values "x.flag")))
        (is (= [""] (values "x.empty")))
        (is (= [] (values "x.missing"))))
      (testing "only the subsection is case-sensitive"
        (is (= ["a\nb = c"] (values "BRANCH.Feat.x.Note")))
        (is (= [] (values "branch.feat.x.note"))))
      (testing "credentials"
        (is (= [{:value "REDACTED" :redacted? true}]
               (map #(select-keys % [:value :redacted?])
                    (config :key "http.https://example.com/.extraHeader"))))
        (is (not (str/includes? (pr-str (config)) "sekrit"))))
      (testing "configuration from the environment"
        (is (= [:command]
               (map :scope
                    (config :key "a.b"
                            :env (assoc (:env base) "GIT_CONFIG_COUNT" "1"
                                        "GIT_CONFIG_KEY_0" "a.b"
                                        "GIT_CONFIG_VALUE_0" "c"))))))
      (are [key] (= :invalid-options (:kind (failure #(config :key key))))
        "user" "" ".name" "user." "user.na me" "a.b\nc.d" "a.b\n" :user.name))))
