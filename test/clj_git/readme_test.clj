(ns clj-git.readme-test
  "The calls in the README name functions that exist, with options that they
  accept. They do not run."
  (:require [clj-git.core]
            [clj-git.impl.check :as check]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def ^:private readme (slurp "README.md"))

(defn- read-forms [code]
  (let [reader (java.io.PushbackReader. (java.io.StringReader. code))]
    (binding [*read-eval* false]
      (doall (take-while #(not= ::end %) (repeatedly #(read reader false ::end)))))))

(def ^:private calls
  "Every `(git/name options)` in the README, also inside other forms."
  (for [[_ code] (re-seq #"(?s)```clojure\n(.*?)```" readme)
        form (tree-seq coll? seq (read-forms code))
        :when (and (seq? form) (symbol? (first form)) (= "git" (namespace (first form))))]
    form))

(deftest calls-are-valid
  (is (< 20 (count calls)))
  (doseq [[f & args :as call] calls
          :let [v (ns-resolve 'clj-git.core (symbol (name f)))]]
    (testing (pr-str call)
      (is (some? v))
      (is (= 1 (count args)))
      (when (and v (not= "error-data" (name f)))
        (let [[_ [_ options]] (:malli/schema (meta v))]
          (is (= [] (check/problems options [] (first args)))))))))

(deftest every-function-is-in-the-readme
  (doseq [sym (keys (ns-publics 'clj-git.core))]
    ;; The name on its own, so `merge!` is not found in `abort-merge!`.
    (is (re-find (re-pattern (str "(?<![a-z!-])" (java.util.regex.Pattern/quote (name sym))
                                  "(?![a-z!-])"))
                 readme)
        (str sym))))

(deftest links-have-a-target
  (doseq [[_ target] (re-seq #"\]\(([^)#]+)\)" readme)
          :when (not (str/starts-with? target "http"))]
    (is (.exists (java.io.File. ^String target)) target)))
