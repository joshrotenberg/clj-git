(ns clj-git.impl.error
  "Builds structured errors and classifies git failures."
  (:require [clojure.string :as str]
            [clj-git.impl.check :as check]))

(defn redact
  "Remove credentials from URLs in `s`. In HTTP URLs a user name alone can be a
  token, so all user information is removed."
  [s]
  (-> s
      (str/replace #"(?i)\b(https?://)[^/\s@]+@" "$1REDACTED@")
      (str/replace #"(?i)\b([a-z][a-z0-9+.-]*://[^/\s@:]+):[^/\s@]+@"
                   "$1:REDACTED@")))

(defn- clean [data]
  (cond-> data
    (:args data) (update :args #(mapv redact %))
    (:out data) (update :out redact)
    (:err data) (update :err redact)))

(defn error
  "An exception with the data described by `clj-git.schema/ErrorData`."
  ([op kind message data] (error op kind message data nil))
  ([op kind message data cause]
   (let [message (redact message)]
     (ex-info message
              (merge (clean data)
                     {:type :clj-git/error :kind kind :op op :message message})
              cause))))

(def ^:private patterns
  ;; Matched in order against stderr. Git runs with LANGUAGE=C, so the text is
  ;; not translated.
  [[#"not a git repository" :not-a-repository]
   [#"must be run in a work tree" :no-work-tree]
   [#"detected dubious ownership" :unsafe-repository]
   [#"\.lock': File exists" :locked]
   [#"does not have any commits yet" :no-commits]
   [#"unknown revision|bad revision|Needed a single revision|[Nn]ot a valid object name|invalid reference"
    :unknown-revision]])

(defn classify
  "The error kind for a failed git command."
  [{:keys [err]}]
  (or (some (fn [[re kind]] (when (re-find re err) kind)) patterns)
      :command-failed))

(defn summary
  "The line of git output that best describes a failure."
  [{:keys [err exit]}]
  (let [lines (remove str/blank? (str/split-lines err))]
    (or (some #(second (re-find #"^(?:fatal|error): (.*)" %)) lines)
        (first lines)
        (str "git exited with status " exit))))

(defn command-error
  "The exception for a git command that exited with a failure status."
  [op result]
  (error op (classify result) (summary result) result))

(defn reject!
  "Throw `:invalid-options` for the option at `path`."
  [op path message]
  (throw (error op :invalid-options
                (str "Invalid options: " (pr-str path) " " message)
                {:problems [{:path path :problem :invalid :message message}]})))

(defn check-options!
  "Throw `:invalid-options` unless `opts` matches `schema`."
  [op schema opts]
  (when-let [found (seq (check/problems schema [] opts))]
    (throw (error op :invalid-options
                  (str "Invalid options: " (check/describe found))
                  {:problems (vec found)}))))
