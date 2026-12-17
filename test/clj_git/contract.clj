(ns clj-git.contract
  "Assertions that results and errors match their contracts."
  (:require [clj-git.core :as git]
            [clj-git.schema :as schema]
            [clojure.edn :as edn]
            [clojure.test :refer [is]]
            [malli.core :as m]))

(defn valid
  "Return `value` after checking it against `schema` and EDN round trips."
  [schema value]
  (is (m/validate schema value) (pr-str (m/explain schema value)))
  (is (= value (edn/read-string (pr-str value))))
  value)

(defn failure
  "The error data from calling `f`, checked against the error contract."
  [f]
  (let [data (try (f) nil (catch Exception e (git/error-data e)))]
    (is (some? data) "expected a library error")
    (some->> data (valid schema/ErrorData))))
