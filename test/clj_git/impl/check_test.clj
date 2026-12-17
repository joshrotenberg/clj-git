(ns clj-git.impl.check-test
  (:require [clj-git.impl.check :as check]
            [clj-git.schema :as schema]
            [clojure.test :refer [are deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [malli.core :as m]))

(def ^:private option-schemas
  (into {}
        (for [[sym v] (ns-publics 'clj-git.schema)
              :when (re-find #"Options$" (name sym))]
          [sym @v])))

(deftest reports-problems
  (let [schema [:map {:closed true}
                [:args [:vector :string]]
                [:limit {:optional true} [:int {:min 1}]]]]
    (are [opts expected] (= expected (check/problems schema [] opts))
      {:args ["status"]} []
      {} [{:path [:args] :problem :missing}]
      {:args [] :limt 1} [{:path [:limt] :problem :unknown-key}]
      {:args ["a" :b]} [{:path [:args 1] :problem :invalid :expected :string}]
      {:args "status"} [{:path [:args] :problem :invalid :expected [:vector :string]}]
      {:args [] :limit 0} [{:path [:limit] :problem :invalid :expected [:int {:min 1}]}]
      nil [{:path [] :problem :invalid :expected :map}])))

(deftest problems-do-not-contain-values
  (is (not (re-find #"hunter2"
                    (pr-str (check/problems schema/ExecOptions []
                                            {:args ["x"] :env {"P" :hunter2}
                                             :in {:pw "hunter2"}}))))))

(def ^:private junk
  (gen/one-of [gen/string-ascii gen/boolean gen/small-integer gen/keyword
               (gen/return nil)
               (gen/vector gen/string-ascii 0 3)
               (gen/map gen/string-ascii gen/string-ascii {:max-elements 2})]))

(defn- option-map-gen [schema]
  (let [ks (keep #(when (vector? %) (first %)) schema)]
    (gen/map (gen/elements (conj (vec ks) :not-an-option)) junk
             {:max-elements 5})))

(deftest agrees-with-malli
  (doseq [[sym schema] option-schemas]
    (testing sym
      (let [valid? (m/validator schema)
            result (tc/quick-check
                    200
                    (prop/for-all [opts (option-map-gen schema)]
                                  (= (valid? opts)
                                     (empty? (check/problems schema [] opts)))))]
        (is (:pass? result) (pr-str (:shrunk result)))))))
