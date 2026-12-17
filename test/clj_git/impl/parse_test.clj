(ns clj-git.impl.parse-test
  (:require [clj-git.impl.parse :as parse]
            [clojure.test :refer [are deftest is]]))

(deftest chomp
  (are [in out] (= out (parse/chomp in))
    "a\n" "a", "a" "a", "a \n\n" "a \n", "" ""))

(deftest repository
  (is (= {:git-dir "/r/.git/worktrees/w" :common-dir "/r/.git" :bare? false
          :inside-work-tree? true :linked-worktree? true :object-format :sha1}
         (parse/repository "/r/.git/worktrees/w\n/r/.git\nfalse\ntrue\nsha1\n")))
  (is (nil? (parse/repository "unexpected"))))
