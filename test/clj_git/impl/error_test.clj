(ns clj-git.impl.error-test
  (:require [clj-git.impl.error :as error]
            [clojure.test :refer [are deftest is]]))

(deftest classifies-stderr
  (are [err kind] (= kind (error/classify {:err err}))
    "fatal: not a git repository (or any of the parent directories): .git" :not-a-repository
    "fatal: detected dubious ownership in repository at '/x'" :unsafe-repository
    "fatal: Unable to create '/x/.git/index.lock': File exists." :locked
    "fatal: ambiguous argument 'x': unknown revision or path not in the working tree." :unknown-revision
    "fatal: this operation must be run in a work tree" :no-work-tree
    "fatal: your current branch 'main' does not have any commits yet" :no-commits
    "fatal: something else" :command-failed
    "" :command-failed))

(deftest summarizes-output
  (are [err summary] (= summary (error/summary {:err err :exit 3}))
    "warning: w\nfatal: the reason\nhint: h" "the reason"
    "\nplain text\nmore" "plain text"
    "" "git exited with status 3"))

(deftest redacts-credentials
  (are [in out] (= out (error/redact in))
    "https://token@example.com/a.git" "https://REDACTED@example.com/a.git"
    "x https://u:p@example.com/a y" "x https://REDACTED@example.com/a y"
    "ssh://git@example.com/a" "ssh://git@example.com/a"
    "ssh://git:pw@example.com/a" "ssh://git:REDACTED@example.com/a"
    "git@example.com:a/b" "git@example.com:a/b"
    "https://example.com/a@b" "https://example.com/a@b")
  (let [secret "https://u:hunter2@example.com/a"
        e (error/error :x :command-failed secret
                       {:args ["clone" secret] :out secret :err secret})]
    (is (not (re-find #"hunter2" (str (ex-message e) (pr-str (ex-data e))))))))
