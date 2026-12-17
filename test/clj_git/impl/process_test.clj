(ns clj-git.impl.process-test
  (:require [clj-git.impl.process :as process]
            [clojure.test :refer [deftest is testing]]))

(deftest environment
  (let [inherited {"PATH" "/bin" "GIT_DIR" "/other/.git" "GIT_INDEX_FILE" "/i"
                   "LANGUAGE" "de" "GIT_SSH_COMMAND" "ssh -v"}]
    (testing "an explicit directory decides the repository"
      (is (= {"PATH" "/bin" "LANGUAGE" "C" "GIT_TERMINAL_PROMPT" "0"
              "GIT_SSH_COMMAND" "ssh -v"}
             (process/environment inherited {:cwd "/x"}))))
    (testing "without one, git's own variables apply"
      (is (= "/other/.git"
             (get (process/environment inherited {}) "GIT_DIR"))))
    (testing ":env wins"
      (is (= {"GIT_DIR" "/mine" "LANGUAGE" "fr"}
             (select-keys (process/environment
                           inherited {:cwd "/x" :env {"GIT_DIR" "/mine"
                                                      "LANGUAGE" "fr"}})
                          ["GIT_DIR" "LANGUAGE"]))))))
