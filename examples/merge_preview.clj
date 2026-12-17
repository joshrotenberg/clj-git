(ns merge-preview
  "What a merge would do, without a change to any branch or to your work tree.

  From a shell, in the directory of clj-git:

      bb examples/merge_preview.clj /work/app main feat/x

  From a REPL:

      (merge-preview/preview {:cwd \"/work/app\" :into \"main\" :rev \"feat/x\"})"
  (:require [clj-git.core :as git]
            [clojure.java.io :as io]
            [clojure.pprint :refer [pprint]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- try-merge!
  "Merge in the work tree at `:cwd` and leave it without changes."
  [opts rev]
  (try
    (let [before (:oid (git/current-branch opts))
          {:keys [result commit]} (git/merge! (assoc opts :rev rev))]
      {:result result
       :files (mapv #(select-keys % [:path :status :additions :deletions])
                    (git/changed-files (assoc opts :from before :to (:oid commit))))})
    (catch Exception e
      (let [{:keys [clean? conflicted]} (git/status opts)]
        ;; Also after another failure, such as a hook that stops the commit.
        (when-not clean? (git/abort-merge! opts))
        (if (= :conflict (:kind (git/error-data e)))
          {:result :conflict :files conflicted}
          (throw e))))))

(defn preview
  "Takes `:cwd` and the other common options, `:into` (the branch that would
  change) and `:rev` (what to merge). Returns `:result`, which is `:merged`,
  `:fast-forward`, `:up-to-date` or `:conflict`, and `:files`.

  The merge happens in a temporary work tree with a detached HEAD. The settings
  and hooks of the repository apply to it."
  [{:keys [into rev] :as opts}]
  (let [common (dissoc opts :into :rev)
        dir (.toFile (Files/createTempDirectory "merge-preview" (make-array FileAttribute 0)))
        path (str (io/file (.getCanonicalPath dir) "tree"))]
    (try
      (git/add-worktree! (assoc common :path path :detach into))
      (try
        (try-merge! (assoc common :cwd path) rev)
        (finally
          (git/remove-worktree! (assoc common :path path))))
      (finally
        (.delete dir)))))

(when (= *file* (System/getProperty "babashka.file"))
  (let [[cwd into rev] *command-line-args*]
    (pprint (preview {:cwd cwd :into into :rev rev}))))
