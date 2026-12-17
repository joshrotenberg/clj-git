(ns clj-git.schema
  "Contracts for the public API, written as Malli schemas in plain data.

  This namespace does not depend on Malli. Every var holds EDN, so a consumer
  can read the schemas, serialize them, or pass them to Malli. The library
  checks option maps against the same data with a small built-in checker.")

;; Common options

(def Cwd
  "A directory. Git runs here."
  [:string {:min 1}])

(def Env
  "Variables added to the inherited environment."
  [:map-of :string :string])

(def Program
  "Name or path of the git executable."
  [:string {:min 1}])

(def TimeoutMs
  "Milliseconds before the process is stopped."
  [:int {:min 1}])

(def common-entries
  "Map entries that every operation accepts."
  [[:cwd {:optional true} Cwd]
   [:env {:optional true} Env]
   [:program {:optional true} Program]
   [:timeout-ms {:optional true} TimeoutMs]])

(defn options
  "An options schema: the common entries and then `entries`. Closed, so a
  misspelled key is an error."
  [& entries]
  (-> [:map {:closed true}]
      (into common-entries)
      (into entries)))

(def Oid
  "A full object id, SHA-1 or SHA-256."
  [:re "^([0-9a-f]{40}|[0-9a-f]{64})$"])

;; exec

(def ExecOptions
  (options
   [:args [:vector :string]]
   [:in {:optional true} :string]
   [:check? {:optional true} :boolean]))

(def ExecResult
  [:map
   [:args [:vector :string]]
   [:exit :int]
   [:out :string]
   [:err :string]])

;; Repository

(def RepositoryOptions (options))

(def Repository
  [:map
   [:root [:maybe :string]]
   [:git-dir :string]
   [:common-dir :string]
   [:bare? :boolean]
   [:linked-worktree? :boolean]
   [:object-format [:enum :sha1 :sha256]]])

;; Errors

(def ErrorKind
  [:enum
   :invalid-options
   :invalid-cwd
   :program-not-found
   :timeout
   :parse-failed
   :not-a-repository
   :unsafe-repository
   :unknown-revision
   :locked
   :command-failed])

(def ErrorData
  "The `ex-data` of every exception the library throws. Process keys are
  present when git ran."
  [:map
   [:type [:= :clj-git/error]]
   [:kind ErrorKind]
   [:op :keyword]
   [:message :string]
   [:problems {:optional true} [:vector :map]]
   [:cwd {:optional true} :string]
   [:args {:optional true} [:vector :string]]
   [:exit {:optional true} :int]
   [:out {:optional true} :string]
   [:err {:optional true} :string]
   [:timeout-ms {:optional true} :int]])
