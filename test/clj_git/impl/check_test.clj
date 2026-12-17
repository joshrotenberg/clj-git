(ns clj-git.impl.check-test
  (:require [clj-git.impl.check :as check]
            [clj-git.schema :as schema]
            [clojure.test :refer [are deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [malli.core :as m]
            [malli.error :as me]))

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
      {} [{:path [:args] :problem :missing :message "is required"}]
      {:args [] :limt 1} [{:path [:limt] :problem :unknown-key
                           :message "is not a known key"}]
      {:args ["a" :b]} [{:path [:args 1] :problem :invalid :expected :string
                         :message "must be text"}]
      {:args "status"} [{:path [:args] :problem :invalid :expected [:vector :string]
                         :message "must be a vector"}]
      {:args [] :limit 0} [{:path [:limit] :problem :invalid :expected [:int {:min 1}]
                            :message "must be an integer of at least 1"}]
      nil [{:path [] :problem :invalid :expected :map :message "must be a map"}])))

(deftest messages
  (are [schema value expected] (= expected (check/describe (check/problems schema [:x] value)))
    [:string {:min 1}] "" "[:x] must be text that is not empty"
    [:vector {:min 1} :any] [] "[:x] must be a vector that is not empty"
    [:int {:min 1 :max 9}] 10 "[:x] must be an integer from 1 to 9"
    [:enum :a :b] :c "[:x] must be one of :a, :b"
    [:= true] false "[:x] must be true"
    [:or :boolean [:maybe :int]] "" "[:x] must be true or false or must be an integer")
  (testing "no option shows a pattern or a schema"
    (doseq [[sym schema] option-schemas
            part (tree-seq vector? seq schema)
            :when (and (vector? part) (= :re (first part)))]
      (is (re-find #"^must " (str (:error/message (second part)))) (pr-str sym part))))
  (testing "Malli gives the same text"
    (let [[schema [k] opts] [schema/CreateBranchOptions [:name] {:name "-x"}]]
      (is (= [(:message (first (check/problems schema [] opts)))]
             (k (me/humanize (m/explain schema opts))))))))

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
