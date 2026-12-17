(ns clj-git.impl.check
  "Checks a value against the subset of Malli's schema data that
  `clj-git.schema` uses for options. Tests compare it with Malli."
  (:require [clojure.string :as str]))

(defn- parts
  "Split a schema into [type properties children]."
  [schema]
  (if (vector? schema)
    (let [[type & more] schema]
      (if (map? (first more))
        [type (first more) (rest more)]
        [type {} more]))
    [schema {} nil]))

(defn- in-range? [{:keys [min max]} n]
  (and (or (nil? min) (<= min n))
       (or (nil? max) (<= n max))))

(defn- message
  "What a value of `schema` must be. A schema can have its own text in
  `:error/message`, as in Malli."
  [schema]
  (let [[type props children] (parts schema)]
    (or (:error/message props)
        (case type
          :string (str "must be text" (when (:min props) " that is not empty"))
          :boolean "must be true or false"
          :keyword "must be a keyword"
          :int (let [{:keys [min max]} props]
                 (cond
                   (and min max) (str "must be an integer from " min " to " max)
                   min (str "must be an integer of at least " min)
                   :else "must be an integer"))
          := (str "must be " (pr-str (first children)))
          :enum (str "must be one of " (str/join ", " (map pr-str children)))
          :or (str/join " or " (distinct (map message children)))
          :vector (str "must be a vector" (when (:min props) " that is not empty"))
          (:map :map-of) "must be a map"
          (:maybe :and) (message (first children))
          (str "must match " (pr-str schema))))))

(defn- invalid [path schema]
  {:path path :problem :invalid :expected schema :message (message schema)})

(declare problems)

(defn- map-problems [props entries path value]
  (if-not (map? value)
    [(invalid path :map)]
    (let [entries (for [[k & more] entries]
                    (if (map? (first more))
                      {:key k :props (first more) :schema (second more)}
                      {:key k :props {} :schema (first more)}))
          known (set (map :key entries))]
      (concat
       (for [{k :key :keys [props]} entries
             :when (and (not (:optional props)) (not (contains? value k)))]
         {:path (conj path k) :problem :missing :message "is required"})
       (when (:closed props)
         (for [k (keys value) :when (not (contains? known k))]
           {:path (conj path k) :problem :unknown-key :message "is not a known key"}))
       (mapcat (fn [{k :key :keys [schema]}]
                 (when (contains? value k)
                   (problems schema (conj path k) (get value k))))
               entries)))))

(defn problems
  "Return a sequence of problems with `value`, empty when it is valid. Problems
  name the expected schema and never include the value, which may be secret."
  [schema path value]
  (let [[type props children] (parts schema)
        leaf (fn [ok?]
               (when-not ok?
                 [(invalid path schema)]))]
    (case type
      :any nil
      :string (leaf (and (string? value) (in-range? props (count value))))
      :boolean (leaf (boolean? value))
      :keyword (leaf (keyword? value))
      :int (leaf (and (int? value) (in-range? props value)))
      := (leaf (= (first children) value))
      :enum (leaf (boolean (some #(= % value) children)))
      :re (leaf (and (string? value)
                     (some? (re-find (re-pattern (first children)) value))))
      :and (mapcat #(problems % path value) children)
      :or (leaf (boolean (some #(empty? (problems % path value)) children)))
      :maybe (when (some? value) (problems (first children) path value))
      :vector (if (and (vector? value) (in-range? props (count value)))
                (mapcat (fn [i v] (problems (first children) (conj path i) v))
                        (range) value)
                (leaf false))
      :map-of (if (map? value)
                (mapcat (fn [[k v]]
                          (concat (problems (first children) (conj path k) k)
                                  (problems (second children) (conj path k) v)))
                        value)
                (leaf false))
      :map (map-problems props children path value))))

(defn describe
  "One line of text for a sequence of problems."
  [problems]
  (str/join "; "
            (for [{:keys [path message]} problems]
              (str (if (seq path) (pr-str path) "options") " " message))))
