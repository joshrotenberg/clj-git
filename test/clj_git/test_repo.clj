(ns clj-git.test-repo
  "Temporary repositories, isolated from the user's git configuration."
  (:require [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def env
  ;; `bb test-config` gives another file here.
  {"GIT_CONFIG_GLOBAL" (or (System/getenv "CLJ_GIT_TEST_CONFIG") "/dev/null")
   "GIT_CONFIG_NOSYSTEM" "1"
   "GIT_AUTHOR_NAME" "Ada Author"
   "GIT_AUTHOR_EMAIL" "ada@example.com"
   "GIT_AUTHOR_DATE" "2024-01-02T03:04:05+02:00"
   "GIT_COMMITTER_NAME" "Cam Committer"
   "GIT_COMMITTER_EMAIL" "cam@example.com"
   "GIT_COMMITTER_DATE" "2024-01-02T04:04:05+02:00"})

(defn temp-dir
  "A new directory, as a canonical path (macOS links /var to /private/var)."
  []
  (-> (Files/createTempDirectory "clj git ☃ " (make-array FileAttribute 0))
      .toFile .getCanonicalPath))

(defn delete-tree [path]
  (run! io/delete-file (reverse (file-seq (io/file path)))))

(defmacro with-temp-dir [[sym] & body]
  `(let [~sym (temp-dir)]
     (try ~@body (finally (delete-tree ~sym)))))

(defn sh
  "Run git directly, without the library, and return trimmed output."
  [dir & args]
  (str/trim (:out (apply p/shell {:dir dir :out :string :err :string
                                  :extra-env env}
                         "git" args))))

(defn write! [dir path content]
  (let [f (io/file dir path)]
    (io/make-parents f)
    (spit f content)))

(defn init! [dir]
  (sh dir "init" "-q" "-b" "main"))

(defn commit-file! [dir path content message]
  (write! dir path content)
  (sh dir "add" "-A")
  (sh dir "commit" "-q" "-m" message))
