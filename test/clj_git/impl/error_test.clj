(ns clj-git.impl.error-test
  (:require [clj-git.impl.error :as error]
            [clojure.test :refer [are deftest is testing]]))

(deftest classifies-stderr
  (are [err kind] (= kind (error/classify {:err err}))
    "fatal: not a git repository (or any of the parent directories): .git" :not-a-repository
    "fatal: detected dubious ownership in repository at '/x'" :unsafe-repository
    "fatal: Unable to create '/x/.git/index.lock': File exists." :locked
    "fatal: ambiguous argument 'x': unknown revision or path not in the working tree." :unknown-revision
    "fatal: this operation must be run in a work tree" :no-work-tree
    "fatal: your current branch 'main' does not have any commits yet" :no-commits
    "fatal: pathspec ':(top,literal)a\nb' did not match any files" :path-not-found
    "fatal: something else" :command-failed
    "git@host: Permission denied (publickey).\nfatal: Could not read from remote repository." :access-denied
    "fatal: could not read Username for 'https://host': terminal prompts disabled" :access-denied
    "remote: Invalid username or token.\nfatal: Authentication failed for 'https://host/x/'" :access-denied
    "fatal: unable to access 'https://host/x/': The requested URL returned error: 403" :access-denied
    "remote: Repository not found.\nfatal: repository 'https://host/x/' not found" :remote-not-found
    "fatal: https://host/x/info/refs not valid: is this a git repository?" :remote-not-found
    "ERROR: Repository not found.\nfatal: Could not read from remote repository." :remote-not-found
    "fatal: unable to access 'https://host/x/': Could not resolve host: host" :remote-unavailable
    "ssh: connect to host h port 22: Connection refused\nfatal: Could not read from remote repository." :remote-unavailable
    "error: The branch 'x' is not fully merged.\nIf you are sure" :not-merged
    "error: the branch 'x' is not fully merged\nhint: If you are sure" :not-merged
    "error: Cannot delete branch 'x' checked out at '/p'" :branch-in-use
    "error: cannot delete branch 'x' used by worktree at '/p'" :branch-in-use
    "error: cannot delete branch 'x' used by worktree at '/p' for bisect" :branch-in-use
    "error: branch 'x' not found." :unknown-revision
    "error: branch 'x' not found" :unknown-revision
    "fatal: cannot do a partial commit during a merge." :operation-in-progress
    "fatal: cannot do a partial commit during a cherry-pick." :operation-in-progress
    "" :command-failed))

(deftest summarizes-output
  (are [err summary] (= summary (error/summary {:err err :exit 3}))
    "warning: w\nfatal: the reason\nhint: h" "the reason"
    "\nplain text\nmore" "plain text"
    "" "git exited with status 3"))

(deftest redacts-credentials
  (let [secret "https://u:hunter2@example.com/a"
        e (error/error :x :command-failed secret
                       {:args ["clone" secret] :out secret :err secret})]
    (is (not (re-find #"hunter2" (str (ex-message e) (pr-str (ex-data e))))))))

(deftest explains-a-commit-without-changes
  (let [result {:out "On branch x\n\tnothing to commit.txt\n\nno changes added to commit (use x)\n"
                :err "" :exit 1}]
    (is (= :nothing-to-commit (error/classify result)))
    (is (= "no changes added to commit (use x)" (error/summary result))))
  (testing "file names are indented and do not count"
    (is (= :command-failed
           (error/classify {:out "\tnothing to commit\n" :err ""})))))
