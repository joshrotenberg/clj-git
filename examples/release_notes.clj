(ns release-notes
  "The commits since the last release, grouped by their conventional type.

  From a shell, in the directory of clj-git:

      bb examples/release_notes.clj /work/app

  From a REPL:

      (release-notes/notes {:cwd \"/work/app\"})"
  (:require [clj-git.core :as git]
            [clojure.pprint :refer [pprint]]))

(defn conventional
  "Split the subject of a commit such as \"feat(api)!: add x\". The type is
  `:other` for a subject in another form."
  [{:keys [oid subject message]}]
  (let [[_ type scope bang text]
        (re-matches #"(?s)([a-z]+)(?:\(([^)]+)\))?(!)?: (.+)" subject)]
    (cond-> {:oid oid
             :type (if type (keyword type) :other)
             :subject (or text subject)
             :breaking? (boolean (or bang (re-find #"(?m)^BREAKING[ -]CHANGE: " message)))}
      scope (assoc :scope scope))))

(defn notes
  "Takes `:cwd` and the other common options, and `:rev` (default: \"HEAD\").
  Returns `:since`, the tags of the last release, and `:changes`, a map from type
  to commits, newest first. Any tag is a release. Without one, `:since` is empty
  and all commits are changes."
  [{:keys [rev] :or {rev "HEAD"} :as opts}]
  (let [common (dissoc opts :rev)
        tagged (group-by (comp :oid :target) (git/tags common))
        commits (git/log (assoc common :rev rev))
        release (some #(when (tagged (:oid %)) (:oid %)) commits)
        ;; The log is in order of time, so the position of the release in it does
        ;; not tell which commits the release has.
        commits (if release
                  (git/log (assoc common :rev (str release ".." rev)))
                  commits)]
    {:since (mapv :name (tagged release))
     :changes (->> commits
                   (remove #(< 1 (count (:parents %))))
                   (map conventional)
                   (group-by :type))}))

(when (= *file* (System/getProperty "babashka.file"))
  (pprint (notes {:cwd (or (first *command-line-args*) ".")})))
