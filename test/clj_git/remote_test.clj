(ns clj-git.remote-test
  "Clone, fetch and push with bare repositories on the local disk. No test uses
  the network, except for a closed port on this machine."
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

(defn- setup!
  "A bare remote with one commit, and two clones. Returns their paths."
  [dir]
  (let [[remote a b] (map #(str (io/file dir %)) ["o.git" "a" "b"])]
    (repo/sh dir "init" "-q" "--bare" "-b" "main" remote)
    (.mkdir (io/file a))
    (repo/init! a)
    (repo/commit-file! a "f" "1\n" "one")
    (repo/sh a "remote" "add" "origin" remote)
    (repo/sh a "push" "-q" "origin" "main")
    (repo/sh a "fetch" "-q" "origin")
    (repo/sh dir "clone" "-q" remote b)
    [remote a b]))

(defn- rev [dir name]
  (repo/sh dir "rev-parse" name))

(deftest clone
  (with-temp-dir [dir]
    (let [[remote a] (setup! dir)
          clone! #(valid schema/Repository (git/clone! (apply opts dir %&)))
          kind (kind-of git/clone! dir)]
      (repo/sh a "tag" "v1")
      (repo/commit-file! a "f" "2\n" "two")
      (repo/sh a "push" "-q" "origin" "main" "v1")
      (let [copy (clone! :url "o.git" :path "new ☃/copy")]
        (is (= (str (io/file dir "new ☃/copy")) (:root copy)))
        (is (false? (:bare? copy)))
        (is (= (rev a "main") (rev (:root copy) "HEAD")))
        (is (= [remote] (map :fetch-url (git/remotes (opts (:root copy)))))))
      (is (= (rev a "v1") (rev (:root (clone! :url remote :path (str (io/file dir "tag")) :branch "v1"))
                               "HEAD")))
      (is (true? (:bare? (clone! :url remote :path "bare" :bare? true))))
      (is (= "1" (repo/sh (:root (clone! :url (str "file://" (.getRawPath (.toURI (io/file remote))))
                                         :path "shallow" :depth 1))
                          "rev-list" "--count" "HEAD")))
      (testing "errors"
        (is (= :already-exists (kind :url remote :path "a")))
        (is (= :unknown-revision (kind :url remote :path "x" :branch "nope")))
        (is (= :remote-not-found (kind :url "nothere" :path "x")))
        (is (= :remote-unavailable (kind :url "http://127.0.0.1:1/x.git" :path "x")))
        (is (not (.exists (io/file dir "x"))))
        (let [error (failure #(git/clone! (opts dir :url "http://me:secret@127.0.0.1:1/x.git" :path "x")))]
          (is (not (str/includes? (pr-str error) "secret"))))
        (are [more] (= :invalid-options (apply kind (mapcat identity more)))
          {:url remote}
          {:path "x"}
          {:url "--upload-pack=touch x" :path "x"}
          {:url remote :path "x" :depth 0})))))

(deftest fetch
  (with-temp-dir [dir]
    (let [[remote a b] (setup! dir)
          fetch! #(valid schema/Fetched (git/fetch! (apply opts b %&)))
          kind (kind-of git/fetch! b)
          old (rev a "main")
          before (repo/sh b "for-each-ref" "refs/heads")]
      (is (= [] (fetch! :remote "origin")))
      (repo/commit-file! a "f" "2\n" "two")
      (repo/sh a "tag" "v1")
      (repo/sh a "push" "-q" "origin" "main" "main:topic" "v1")
      (is (= #{{:ref "refs/remotes/origin/main" :result :fast-forward
                :old-oid old :new-oid (rev a "main")}
               {:ref "refs/remotes/origin/topic" :result :created
                :old-oid nil :new-oid (rev a "main")}
               {:ref "refs/tags/v1" :result :created :old-oid nil :new-oid (rev a "main")}}
             (set (fetch! :remote "origin"))))
      (is (= before (repo/sh b "for-each-ref" "refs/heads")))
      (testing "prune and forced updates"
        (repo/sh a "push" "-q" "origin" ":topic")
        (repo/sh a "push" "-q" "--force" "origin" (str old ":main"))
        (is (= [[:forced "refs/remotes/origin/main"]]
               (map (juxt :result :ref) (fetch! :remote "origin" :prune? false))))
        (is (= [{:ref "refs/remotes/origin/topic" :result :pruned
                 :old-oid (rev a "main") :new-oid nil}]
               (fetch! :remote "origin" :prune? true))))
      (testing "a ref without a destination, such as the head of a pull request"
        (repo/sh remote "update-ref" "refs/pull/1/head" old)
        (dotimes [_ 2]
          (is (= [{:ref "FETCH_HEAD" :result :created :old-oid nil :new-oid old}]
                 (fetch! :remote "origin" :refspecs ["refs/pull/1/head"]))))
        (is (= before (repo/sh b "for-each-ref" "refs/heads"))))
      (testing "a local branch is not replaced without a request"
        (repo/sh b "branch" "mine" "v1")
        (let [error (failure #(git/fetch! (opts b :remote remote :refspecs ["main:mine"])))]
          (is (= :rejected (:kind error)))
          (is (= [["refs/heads/mine" :rejected]] (map (juxt :ref :result) (:updates error)))))
        (is (= (rev a "main") (rev b "mine")))
        (is (= :invalid-options (kind :remote remote :refspecs ["+main:mine"])))
        (is (= (rev a "main") (rev b "mine"))))
      (is (= :unknown-revision (kind :remote "origin" :refspecs ["nope"])))
      (is (= :remote-not-found (kind :remote "nope")))
      (are [more] (= :invalid-options (apply kind (mapcat identity more)))
        {}
        {:remote "--all"}
        {:remote "origin" :refspecs []}
        {:remote "origin" :refspecs ["--prune"]}))))

(deftest fetch-with-user-configuration
  (with-temp-dir [dir]
    (let [[remote a b] (setup! dir)
          old (rev a "main")]
      (repo/commit-file! a "f" "2\n" "two")
      (repo/sh a "push" "-q" "origin" "main")
      (git/fetch! (opts b :remote "origin"))
      (repo/sh a "push" "-q" "--force" "origin" (str old ":main"))
      (testing "a commit that only a local branch has"
        (repo/sh b "config" "fetch.showForcedUpdates" "false")
        (repo/sh b "branch" "mine" "origin/main")
        (is (= :rejected
               (:kind (failure #(git/fetch! (opts b :remote remote :refspecs ["main:mine"]))))))
        (is (= (rev a "main") (rev b "mine")))
        (is (= [:forced] (map :result (git/fetch! (opts b :remote "origin"))))))
      (testing "a tag that only exists here"
        (repo/sh b "config" "fetch.pruneTags" "true")
        (repo/sh b "tag" "local")
        (is (= [] (git/fetch! (opts b :remote "origin" :prune? true))))
        (is (= "local" (repo/sh b "tag")))))))

(deftest push
  (with-temp-dir [dir]
    (let [[remote a b] (setup! dir)
          push! #(valid schema/Pushed (git/push! (apply opts a %&)))
          kind (kind-of git/push! a)
          old (rev a "main")]
      (is (= [{:from "refs/heads/main" :to "refs/heads/main" :result :up-to-date}]
             (push! :remote "origin" :refspecs ["main"])))
      (testing "only what the refspecs name"
        (repo/sh a "config" "push.followTags" "true")
        (repo/commit-file! a "f" "2\n" "two")
        (repo/sh a "tag" "-a" "-m" "x" "v1")
        (is (= [{:from "refs/heads/main" :to "refs/heads/main" :result :fast-forward}
                {:from "HEAD" :to "refs/heads/topic" :result :created}]
               (push! :remote "origin" :refspecs ["main" "HEAD:refs/heads/topic"])))
        (is (= [(rev a "main") ""] [(rev remote "main") (repo/sh remote "tag")]))
        (is (= [:created] (map :result (push! :remote remote :refspecs ["refs/tags/v1"]))))
        (is (= "v1" (repo/sh remote "tag"))))
      (testing "upstream"
        (repo/sh a "branch" "other")
        (push! :remote "origin" :refspecs ["other"] :set-upstream? true)
        (is (= "refs/remotes/origin/other"
               (repo/sh a "for-each-ref" "--format=%(upstream)" "refs/heads/other"))))
      (testing "the remote has other commits"
        (repo/sh b "pull" "-q" "--ff-only")
        (repo/commit-file! b "g" "b\n" "from b")
        (repo/sh b "push" "-q" "origin" "main")
        (repo/commit-file! a "f" "3\n" "three")
        (repo/sh a "branch" "fine")
        (let [theirs (rev b "main")
              error (failure #(git/push! (opts a :remote "origin" :refspecs ["main" "fine"])))]
          (is (= :not-fast-forward (:kind error)))
          (is (= [["refs/heads/main" :rejected "fetch first"] ["refs/heads/fine" :created nil]]
                 (sort-by second #(compare (str %2) (str %1))
                          (map (juxt :to :result :reason) (:updates error)))))
          (is (= theirs (rev remote "main")))
          (is (= :rejected (kind :remote "origin" :refspecs ["main"] :force-with-lease {"main" old})))
          (is (= theirs (rev remote "main")))
          (is (= [:forced] (map :result (push! :remote "origin" :refspecs ["main"]
                                               :force-with-lease {"main" theirs}))))
          (is (= (rev a "main") (rev remote "main")))))
      (testing "a hook of the remote refuses"
        (let [hook (io/file remote "hooks/pre-receive")]
          (io/make-parents hook)
          (spit hook "#!/bin/sh\necho no >&2\nexit 1\n")
          (.setExecutable hook true)
          (repo/commit-file! a "f" "4\n" "four")
          (let [error (failure #(git/push! (opts a :remote "origin" :refspecs ["main"])))]
            (is (= [:rejected "pre-receive hook declined"]
                   [(:kind error) (:reason (first (:updates error)))])))))
      (is (= :unknown-revision (kind :remote "origin" :refspecs ["nope"])))
      (is (= :remote-not-found (kind :remote "nope" :refspecs ["main"])))
      (is (= :remote-unavailable (kind :remote "http://127.0.0.1:1/x" :refspecs ["main"])))
      (are [more] (= :invalid-options (apply kind :remote "origin" (mapcat identity more)))
        {}
        {:refspecs []}
        {:refspecs ["+main"]}
        {:refspecs [":main"]}
        {:refspecs ["--force"]}
        {:refspecs ["main"] :force? true}
        {:refspecs ["main"] :force-with-lease {"main" "HEAD"}}))))

(deftest pull
  (with-temp-dir [dir]
    (let [[remote a b] (setup! dir)
          pull! #(valid schema/Merge (git/pull! (apply opts b :remote "origin" :branch "main" %&)))
          kind (fn [& more]
                 (:kind (failure #(git/pull! (apply opts b :remote "origin" :branch "main" more)))))]
      (repo/sh b "config" "pull.rebase" "true")
      (is (= :up-to-date (:result (pull!))))
      (repo/commit-file! a "f" "2\n" "two")
      (repo/sh a "push" "-q" "origin" "main")
      (let [{:keys [result commit]} (pull!)]
        (is (= :fast-forward result))
        (is (= (rev a "main") (:oid commit) (rev b "HEAD") (rev b "origin/main")))
        (is (= "2\n" (slurp (io/file b "f")))))
      (testing "both sides have new commits"
        (repo/commit-file! a "g" "a\n" "three")
        (repo/sh a "push" "-q" "origin" "main")
        (repo/commit-file! b "h" "b\n" "from b")
        (let [before (rev b "HEAD")]
          (is (= :not-fast-forward (kind)))
          (is (= before (rev b "HEAD")))
          (is (= (rev a "main") (rev b "origin/main")) "the fetch stays")
          (let [{:keys [result commit]} (pull! :fast-forward :allow)]
            (is (= :merged result))
            (is (= [before (rev a "main")] (:parents commit))))))
      (testing "a conflict"
        (repo/commit-file! a "f" "a\n" "a")
        (repo/sh a "push" "-q" "origin" "main")
        (repo/commit-file! b "f" "b\n" "b")
        (let [before (rev b "HEAD")]
          (is (= :conflict (kind :fast-forward :allow)))
          (is (= ["f"] (map :path (:conflicted (git/status (opts b))))))
          (is (= :conflict (kind)))
          (git/abort-merge! (opts b))
          (is (= [before ""] [(rev b "HEAD") (repo/sh b "status" "--porcelain")]))))
      (testing "local changes in the way"
        (repo/sh b "reset" "-q" "--hard" "HEAD~1")
        (repo/sh b "reset" "-q" "--hard" "origin/main~1")
        (repo/write! b "f" "dirty\n")
        (is (= :would-overwrite (kind)))
        (is (= "dirty\n" (slurp (io/file b "f")))))
      (testing "a repository without commits"
        (let [empty-repo (str (io/file dir "empty"))]
          (.mkdir (io/file empty-repo))
          (repo/init! empty-repo)
          (is (= (rev a "main")
                 (get-in (git/pull! (opts empty-repo :remote remote :branch "main"))
                         [:commit :oid])))))
      (is (= :unknown-revision (kind :branch "nope")))
      (is (= :remote-not-found (kind :remote "nope")))
      (are [more] (= :invalid-options (:kind (failure #(git/pull! (merge (opts b) more)))))
        {}
        {:remote "origin"}
        {:remote "origin" :branch "+main"}
        {:remote "origin" :branch "main:other"}
        {:remote "origin" :branch "main" :rebase? true}))))
