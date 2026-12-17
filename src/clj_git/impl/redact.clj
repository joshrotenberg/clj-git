(ns clj-git.impl.redact
  "Removes credentials from text and configuration."
  (:require [clojure.string :as str]))

(defn text
  "Remove credentials from URLs in `s`. In HTTP URLs a user name alone can be a
  token, so all user information is removed."
  [s]
  (-> s
      (str/replace #"(?i)\b(https?://)[^/\s]+@" "$1REDACTED@")
      (str/replace #"(?i)\b([a-z][a-z0-9+.-]*://[^/\s@:]*):[^/\s]+@"
                   "$1:REDACTED@")))

(def ^:private secret-name
  #"(?i)token|secret|passw|pass$|extraheader$|api-?key$|private-?key$")

(defn- secret? [key value]
  (let [variable (subs key (inc (str/last-index-of key ".")))]
    (and (not (contains? #{"" "true" "false"} value))
         (or (re-find secret-name variable)
             ;; An inline helper is a shell command that can print a password.
             (and (= "helper" variable) (str/starts-with? value "!"))))))

(defn config-entry
  "Remove credentials from a configuration entry. Adds `:redacted? true` when
  something was removed."
  [{:keys [key value] :as entry}]
  (let [clean (cond-> (update entry :key text)
                value (assoc :value (if (secret? key value) "REDACTED" (text value))))]
    (cond-> clean (not= entry clean) (assoc :redacted? true))))
