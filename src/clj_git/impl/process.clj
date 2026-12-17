(ns clj-git.impl.process
  "Runs git. All process execution in the library goes through `run`."
  (:require [babashka.process :as p]
            [clj-git.impl.error :as error])
  (:import [java.io File IOException]))

(def ^:private repository-variables
  ;; These select a repository or index and take priority over the working
  ;; directory. Git sets them when it runs hooks.
  ["GIT_DIR" "GIT_WORK_TREE" "GIT_INDEX_FILE" "GIT_COMMON_DIR" "GIT_PREFIX"
   "GIT_OBJECT_DIRECTORY" "GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_NAMESPACE"
   "GIT_SHALLOW_FILE" "GIT_GRAFT_FILE" "GIT_REPLACE_REF_BASE"])

(defn environment
  "The complete environment for a git process.

  With an explicit `:cwd`, inherited variables that select another repository
  are removed. LANGUAGE=C keeps messages untranslated without changing the
  character set that hooks see. Entries in `:env` win over everything."
  [inherited {:keys [cwd env]}]
  (merge (cond-> inherited
           cwd (as-> m (apply dissoc m repository-variables)))
         {"LANGUAGE" "C"
          "GIT_TERMINAL_PROMPT" "0"}
         env))

(defn- start [op {:keys [cwd program args in bytes?] :as opts}]
  (when (and cwd (not (.isDirectory (File. ^String cwd))))
    (throw (error/error op :invalid-cwd (str "Not a directory: " cwd) {:cwd cwd})))
  (try
    (p/process (into [program] args)
               (cond-> {:in (or in "")
                        :in-enc "UTF-8"
                        :out (if bytes? :bytes :string)
                        :out-enc "UTF-8"
                        :err :string
                        :err-enc "UTF-8"
                        :env (environment (into {} (System/getenv)) opts)}
                 cwd (assoc :dir cwd)))
    (catch IOException e
      (throw (error/error op :program-not-found
                          (str "Cannot run program: " program)
                          (cond-> {:args args} cwd (assoc :cwd cwd))
                          e)))))

(defn run
  "Run git and return `{:args :exit :out :err}` with any exit status.

  `opts` takes the common options, `:args` and `:in`. With `:bytes?` a successful
  `:out` is a byte array. Throws when the process cannot start or exceeds
  `:timeout-ms`."
  [op {:keys [cwd args timeout-ms bytes?] :as opts}]
  (let [process (start op (update opts :program #(or % "git")))
        result (if timeout-ms
                 (deref process timeout-ms ::timeout)
                 @process)]
    (if (= ::timeout result)
      (do (p/destroy-tree process)
          (throw (error/error op :timeout
                              (str "git did not finish within " timeout-ms " ms")
                              (cond-> {:args args :timeout-ms timeout-ms}
                                cwd (assoc :cwd cwd)))))
      {:args args
       :exit (:exit result)
       :out (if (and bytes? (not (zero? (:exit result))))
              (String. ^bytes (:out result) "UTF-8")
              (:out result))
       :err (:err result)})))

(defn run-ok
  "Like `run`, but throw a classified error when the exit status is not in
  `ok` (default `#{0}`)."
  ([op opts] (run-ok op opts #{0}))
  ([op {:keys [cwd] :as opts} ok]
   (let [result (run op opts)]
     (if (contains? ok (:exit result))
       result
       (throw (error/command-error
               op (cond-> result cwd (assoc :cwd cwd))))))))
