(ns clj-git.show-test
  (:require [clj-git.contract :refer [failure valid]]
            [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clj-git.test-repo :as repo :refer [with-temp-dir]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]])
  (:import [java.util Base64]))

(defn- opts [dir & {:as more}]
  (merge {:cwd dir :env repo/env} more))

(deftest show
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [show (fn [& more] (valid schema/Show (git/show (apply opts dir more))))
          files #(mapv (juxt :path :status (comp count :hunks)) (:files %))]
      (is (= :unknown-revision (:kind (failure #(git/show (opts dir))))))
      (repo/commit-file! dir "a" "1\n" "one")
      (testing "a root commit"
        (is (= [["a" :added 1]] (files (show)))))
      (repo/sh dir "switch" "-q" "-c" "topic")
      (repo/commit-file! dir "b" "1\n" "two")
      (repo/sh dir "switch" "-q" "main")
      (repo/commit-file! dir "c" "1\n" "three")
      (repo/sh dir "merge" "-q" "--no-ff" "-m" "merge" "topic")
      (testing "a merge, against its first parent"
        (is (= ["merge" 2 [["b" :added 1]]]
               ((juxt :subject (comp count :parents) files) (show)))))
      (testing "the commit is the same as in log"
        (is (= (git/log (opts dir :rev "topic" :limit 1))
               [(dissoc (show :rev "topic") :files)])))
      (repo/sh dir "tag" "-a" "-m" "note" "v1" "topic")
      (is (= "two" (:subject (show :rev "v1"))))
      (repo/sh dir "mv" "a" "z")
      (repo/sh dir "commit" "-q" "-m" "rename")
      (is (= [["z" :renamed 0]] (files (show))))
      (is (= [["a" :deleted 1] ["z" :added 1]] (files (show :renames? false))))
      (is (= [] (:files (show :paths ["b"]))))
      (testing "a commit without changes"
        (repo/sh dir "commit" "-q" "--allow-empty" "-m" "empty")
        (is (= [] (:files (show)))))
      (is (= :unknown-revision (:kind (failure #(git/show (opts dir :rev "HEAD:z"))))))
      (is (= :invalid-options (:kind (failure #(git/show (opts dir :rev "a..b")))))))))

(deftest show-file
  (with-temp-dir [dir]
    (repo/init! dir)
    (let [odd "dir/new\nline ☃"
          large (str/join (repeat 200000 "☃\r\n"))
          binary (byte-array (map unchecked-byte [0 255 254 10 65]))]
      (repo/write! dir odd "text ☃\n\n")
      (repo/write! dir "empty" "")
      (repo/write! dir "large" large)
      (with-open [out (io/output-stream (io/file dir "binary"))]
        (.write out binary))
      (repo/sh dir "config" "core.autocrlf" "false")
      (repo/sh dir "add" "-A")
      (repo/sh dir "commit" "-q" "-m" "one")
      (repo/write! dir "empty" "not committed")
      (let [cwd (str dir "/dir")
            content (fn [path & more]
                      (valid :string (git/show-file (apply opts cwd :rev "HEAD" :path path more))))
            kind (fn [rev path]
                   (:kind (failure #(git/show-file (opts cwd :rev rev :path path)))))]
        (is (= "text ☃\n\n" (content odd)))
        (is (= "" (content "empty")))
        (is (= large (content "large")))
        (testing "binary content"
          (is (= :not-text (kind "HEAD" "binary")))
          (is (= (seq binary)
                 (seq (.decode (Base64/getDecoder)
                               ^String (content "binary" :encoding :base64))))))
        (are [rev path expected] (= expected (kind rev path))
          "HEAD" "missing" :path-not-found
          "HEAD" "dir" :path-not-found
          "nope" "empty" :unknown-revision
          "HEAD" "./empty" :invalid-options
          "HEAD" "../empty" :invalid-options
          "HEAD" "/empty" :invalid-options
          "HEAD" "" :invalid-options
          "--batch" "empty" :invalid-options)))))
