(ns clj-git.metadata-test
  "Every public function, found through its namespace and described by its
  metadata. A new function is covered without a change here."
  (:require [clj-git.core :as core]
            [clj-git.generate :as generate]
            [clj-git.schema :as schema]
            [clojure.set :as set]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.properties :as prop]
            [malli.core :as m]))

(def common #{:cwd :env :program :timeout-ms})

(def functions
  "The operations: every public function, except for `error-data`."
  (dissoc (ns-publics 'clj-git.core) 'error-data))

(defn- options-schema [v]
  (let [[_ [_ options]] (:malli/schema (meta v))]
    options))

(defn- option-keys [v]
  (set (keep #(when (vector? %) (first %)) (options-schema v))))

(defn- listed
  "The options at the start of the list items in a docstring, before it describes
  the result. One item can have more than one, with commas between them."
  [doc]
  (set (for [[_ item] (re-seq #"(?m)^\s+- ((?:`:[a-z?-]+`(?:,\s+(?:and )?)?)+)"
                              (first (str/split doc #"Returns")))
             [_ k] (re-seq #"`:([a-z?-]+)`" item)]
         (keyword k))))

(defn- mentioned [doc]
  (set (map (comp keyword second) (re-seq #"`:([a-z?-]+)" doc))))

(defn- referenced
  "Docstrings of the functions that a docstring names."
  [doc]
  (for [[_ s] (re-seq #"`([a-z][a-z-]*!?)`" doc)
        :let [v (get functions (symbol s))]
        :when v]
    (:doc (meta v))))

(deftest metadata
  (doseq [[sym v] (ns-publics 'clj-git.core)
          :let [{:keys [doc arglists] :malli/keys [schema]} (meta v)]]
    (testing sym
      (is (not (str/blank? doc)))
      (is (= 1 (count arglists)))
      (is (= :=> (m/type (m/schema schema)))))))

(def destructive
  "The functions that can discard work whatever their options are."
  '#{abort-cherry-pick! abort-merge! remove-worktree! stash-drop!})

(deftest effects
  ;; A caller that admits operations by their effect must never see a function
  ;; that can change something as a read, or one that can discard work as a
  ;; plain write.
  (doseq [[sym v] (ns-publics 'clj-git.core)
          :let [{effect :clj-git/effect risky :clj-git/destructive-options} (meta v)]]
    (testing sym
      (is (#{:none :read :write :destructive :unknown} effect))
      (is (= (str/ends-with? (name sym) "!") (contains? #{:write :destructive} effect)))
      (is (= (contains? destructive sym) (= :destructive effect)))
      (when risky
        (is (= :write effect))
        (is (set? risky))
        (is (seq risky))
        (is (set/subset? risky (option-keys v)))
        (is (set/subset? risky (mentioned (:doc (meta v)))) "documented"))))
  (is (= :unknown (:clj-git/effect (meta #'core/exec))))
  (is (= :none (:clj-git/effect (meta #'core/error-data))))
  (is (= #{:force-with-lease} (:clj-git/destructive-options (meta #'core/push!)))))

(deftest docstrings-and-schemas-agree
  (doseq [[sym v] functions
          :let [doc (:doc (meta v))
                ks (option-keys v)]]
    (testing sym
      (is (true? (:closed (second (options-schema v)))) "unknown options are errors")
      (is (set/subset? common ks))
      (is (empty? (set/difference ks common (mentioned (str/join (cons doc (referenced doc))))))
          "options without documentation")
      (is (empty? (set/difference (listed doc) ks))
          "documented options that do not exist"))))

(defn- error-of [f opts]
  (try (f opts) nil (catch Exception e (core/error-data e))))

(deftest options-are-checked-first
  ;; With a program that does not exist, a process would be another kind of error.
  (doseq [[sym v] functions
          opts [nil [] {:not-an-option 1} {:timeout-ms 0}]]
    (testing [sym opts]
      (let [error (error-of v (cond-> opts (map? opts) (assoc :program "/does/not/exist")))]
        (is (= [:invalid-options (keyword sym)] [(:kind error) (:op error)]))
        (is (m/validate schema/ErrorData error))))))

(defn- option-schema-without-common [v]
  (into [:map] (remove #(common (first %)) (filter vector? (options-schema v)))))

(defn- unsafe-arguments
  "Values from the options that a command could read as a flag: arguments that
  start with a dash, before `--`."
  [opts args]
  (let [values (set (filter string? (tree-seq coll? seq opts)))]
    (filter #(and (str/starts-with? % "-") (values %))
            (take-while #(not= "--" %) args))))

(deftest valid-options-make-a-command
  (doseq [[sym v] (dissoc functions 'exec)]
    (testing sym
      (let [schema (option-schema-without-common v)
            started (atom 0)
            result
            (tc/quick-check
             100
             (prop/for-all [opts (generate/value schema)]
                           (let [{:keys [kind args] :as error}
                                 (error-of v (assoc opts :program "/does/not/exist"))]
                             (when (= :program-not-found kind) (swap! started inc))
                             ;; Rules between options are not part of the schemas.
                             (and (contains? #{:program-not-found :invalid-options} kind)
                                  (m/validate schema/ErrorData error)
                                  (every? #(and (string? %) (not (str/includes? % "\u0000"))) args)
                                  (empty? (unsafe-arguments opts args))))))]
        (is (:pass? result) (pr-str (:shrunk result)))
        (is (pos? @started) "no generated options started a command")))))
