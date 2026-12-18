(ns clj-git.schema
  "Contracts for the public API, written as Malli schemas in plain data.

  This namespace does not depend on Malli. Every var holds EDN, so a consumer
  can read the schemas, serialize them, or pass them to Malli. The library
  checks option maps against the same data with a small built-in checker.")

;; Common options

(def Arg
  "Text for a process argument. It cannot contain a NUL character."
  [:re {:error/message "must be text without NUL characters"}
   "^[^\\x00]*$"])

(def Cwd
  "A directory. Git runs here."
  [:string {:min 1}])

(def Env
  "Variables added to the inherited environment."
  [:map-of Arg Arg])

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
  [:re {:error/message "must be a full object id in lower case"}
   "^([0-9a-f]{40}|[0-9a-f]{64})$"])

;; exec

(def ExecOptions
  (options
   [:args [:vector Arg]]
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

;; Revisions and commits

(def Rev
  "A revision such as \"HEAD~2\", a branch, a tag or an object id."
  [:re {:error/message "must be a revision in one line, without a leading dash"}
   "^(?!-)[^\\x00\\r\\n]+\\z"])

(def SingleRev
  "A revision that names one object. Ranges and exclusions are not allowed."
  [:and Rev [:re {:error/message "must name one object, not a range"}
             "^(?!\\^)(?!.*\\.\\.)(?!.*\\^[!@]\\z)(?!.*\\^-\\d*\\z)"]])

(def CurrentBranchOptions (options))

(def CurrentBranch
  [:map
   [:name [:maybe :string]]
   [:oid [:maybe Oid]]
   [:detached? :boolean]
   [:unborn? :boolean]])

(def ResolveRevOptions
  (options
   [:rev Rev]))

(def ResolvedRev
  [:map
   [:oid Oid]
   [:type [:enum :commit :tree :blob :tag]]])

(def Person
  "`:date` is ISO 8601 with the original offset. It is nil when the commit has
  no valid date."
  [:map
   [:name :string]
   [:email :string]
   [:date [:maybe :string]]])

(def Commit
  [:map
   [:oid Oid]
   [:tree Oid]
   [:parents [:vector Oid]]
   [:author Person]
   [:committer Person]
   [:subject :string]
   [:message :string]])

;; Status

(def Path
  "A path. In an option it is literal, and either relative to the top of the
  work tree or absolute. In a result it is relative to the top."
  [:re {:error/message "must be a path that is not empty"}
   "^[^\\x00]+$"])

(def Paths
  "Paths that limit an operation. An empty vector is an error, because git would
  read it as no limit."
  [:vector {:min 1} Path])

(def StatusOptions
  (options
   [:untracked {:optional true} [:enum :no :normal :all]]
   [:ignored? {:optional true} :boolean]
   [:renames? {:optional true} :boolean]
   [:paths {:optional true} Paths]))

(def LogOptions
  (options
   [:rev {:optional true} Rev]
   [:all? {:optional true} :boolean]
   [:limit {:optional true} [:int {:min 0}]]
   [:skip {:optional true} [:int {:min 0}]]
   [:paths {:optional true} Paths]
   [:follow? {:optional true} :boolean]
   [:first-parent? {:optional true} :boolean]
   [:merges {:optional true} [:enum :only :none]]
   [:since {:optional true} Arg]
   [:until {:optional true} Arg]
   [:author {:optional true} Arg]
   [:grep {:optional true} Arg]))

(def Log [:vector Commit])

(def Submodule
  [:map
   [:new-commits? :boolean]
   [:modified? :boolean]
   [:untracked? :boolean]])

(def Change
  "`:orig-path` and `:similarity` are present for renamed and copied files,
  `:submodule` for submodules."
  [:map
   [:path Path]
   [:status [:enum :modified :type-changed :added :deleted :renamed :copied]]
   [:orig-path {:optional true} Path]
   [:similarity {:optional true} [:int {:min 0 :max 100}]]
   [:submodule {:optional true} Submodule]])

(def Conflict
  [:map
   [:path Path]
   [:status [:enum :both-deleted :added-by-us :deleted-by-them :added-by-them
             :deleted-by-us :both-added :both-modified]]
   [:submodule {:optional true} Submodule]])

(def Status
  [:map
   [:branch
    [:map
     [:name [:maybe :string]]
     [:oid [:maybe Oid]]
     [:detached? :boolean]
     [:unborn? :boolean]
     [:upstream [:maybe :string]]
     [:ahead [:maybe :int]]
     [:behind [:maybe :int]]]]
   [:staged [:vector Change]]
   [:unstaged [:vector Change]]
   [:untracked [:vector [:map [:path Path] [:status [:= :untracked]]]]]
   [:conflicted [:vector Conflict]]
   [:ignored {:optional true} [:vector [:map [:path Path] [:status [:= :ignored]]]]]
   [:clean? :boolean]])

;; Diffs

(def diff-entries
  [[:staged? {:optional true} :boolean]
   [:from {:optional true} SingleRev]
   [:to {:optional true} SingleRev]
   [:merge-base? {:optional true} :boolean]
   [:paths {:optional true} Paths]
   [:renames? {:optional true} :boolean]])

(def ChangedFilesOptions (apply options diff-entries))

(def DiffOptions
  (apply options
         [:context {:optional true} [:int {:min 0}]]
         diff-entries))

(def changed-file-entries
  [[:path Path]
   [:status [:enum :modified :type-changed :added :deleted :renamed :copied
             :unmerged]]
   [:orig-path {:optional true} Path]
   [:similarity {:optional true} [:int {:min 0 :max 100}]]
   [:old-mode [:maybe :string]]
   [:new-mode [:maybe :string]]
   [:binary? :boolean]
   [:additions [:maybe :int]]
   [:deletions [:maybe :int]]])

(def ChangedFile
  "`:orig-path` and `:similarity` are present for renamed and copied files. The
  counts are nil for binary files."
  (into [:map] changed-file-entries))

(def ChangedFiles [:vector ChangedFile])

(def DiffStat
  [:map
   [:files :int]
   [:additions :int]
   [:deletions :int]])

(def Hunk
  [:map
   [:old-start :int]
   [:old-lines :int]
   [:new-start :int]
   [:new-lines :int]
   [:section :string]
   [:lines [:vector [:tuple [:enum :context :added :deleted] :string]]]
   [:old-no-newline? :boolean]
   [:new-no-newline? :boolean]])

(def Diff
  [:vector (conj (into [:map] changed-file-entries) [:hunks [:vector Hunk]])])

;; Show

(def ShowOptions
  (options
   [:rev {:optional true} SingleRev]
   [:paths {:optional true} Paths]
   [:renames? {:optional true} :boolean]
   [:context {:optional true} [:int {:min 0}]]))

(def Show
  (conj Commit [:files Diff]))

(def TreePath
  "A path from the top of the tree of a revision."
  [:re {:error/message "must be a path from the top of the tree, without a leading / or ./"}
   "^(?!/|\\.{1,2}(/|\\z))[^\\x00]+\\z"])

(def ShowFileOptions
  (options
   [:rev SingleRev]
   [:path TreePath]
   [:encoding {:optional true} [:enum :utf-8 :base64]]))

;; Branches and tags

(def BranchesOptions
  (options
   [:scope {:optional true} [:enum :local :remote :all]]))

(def Branch
  "`:symref` is present for a branch that points to another one, such as
  origin/HEAD."
  [:map
   [:name :string]
   [:ref :string]
   [:remote? :boolean]
   [:oid Oid]
   [:current? :boolean]
   [:upstream [:maybe :string]]
   [:ahead [:maybe :int]]
   [:behind [:maybe :int]]
   [:worktree [:maybe :string]]
   [:symref {:optional true} :string]])

(def Branches [:vector Branch])

(def TagsOptions (options))

(def Tag
  [:map
   [:name :string]
   [:ref :string]
   [:oid Oid]
   [:annotated? :boolean]
   [:target [:map
             [:oid Oid]
             [:type [:enum :commit :tree :blob :tag]]]]
   [:tagger [:maybe Person]]
   [:subject [:maybe :string]]])

(def Tags [:vector Tag])

;; Work trees, remotes and configuration

(def WorktreesOptions (options))

(def Worktree
  "`:lock-reason` is present for a locked work tree, and `:prunable-reason` for a
  prunable one."
  [:map
   [:path :string]
   [:main? :boolean]
   [:bare? :boolean]
   [:oid [:maybe Oid]]
   [:branch [:maybe :string]]
   [:detached? :boolean]
   [:locked? :boolean]
   [:lock-reason {:optional true} [:maybe :string]]
   [:prunable? :boolean]
   [:prunable-reason {:optional true} [:maybe :string]]])

(def Worktrees [:vector Worktree])

(def RemotesOptions (options))

(def Remote
  [:map
   [:name :string]
   [:fetch-url [:maybe :string]]
   [:push-urls [:vector :string]]])

(def Remotes [:vector Remote])

(def ConfigOptions
  (options
   [:key {:optional true} [:re {:error/message "must be a key with a section, such as user.name"}
                           "^[A-Za-z0-9-]+(\\.[^\\x00\\n]*)?\\.[A-Za-z][A-Za-z0-9-]*\\z"]]))

(def ConfigEntry
  "`:redacted?` is present, and true, when a credential was removed."
  [:map
   [:key :string]
   [:value [:maybe :string]]
   [:scope :keyword]
   [:origin :string]
   [:redacted? {:optional true} [:= true]]])

(def Config [:vector ConfigEntry])

;; Changes to a repository

(def InitOptions
  (options
   [:path Path]
   [:bare? {:optional true} :boolean]
   [:initial-branch {:optional true} [:re {:error/message "must be a name without white space that does not start with a dash"}
                                      "^(?!-)[^\\x00\\s]+\\z"]]))

(def Init
  (conj Repository [:created? :boolean]))

(def StageOptions
  "Either `:paths` or `:all?` is required."
  (options
   [:paths {:optional true} Paths]
   [:all? {:optional true} [:= true]]))

(def Message
  "Text with at least one character that is not white space."
  [:re {:error/message "must be text that is not blank"}
   "^[^\\x00]*[^\\x00\\s][^\\x00]*\\z"])

(def CommitOptions
  "`:message` is required unless `:amend?` is true."
  (options
   [:message {:optional true} Message]
   [:amend? {:optional true} :boolean]
   [:allow-empty? {:optional true} :boolean]
   [:paths {:optional true} Paths]))

(def RefName
  "The name of a new or existing branch or tag. Git checks the rest of its
  rules."
  [:re {:error/message "must be a name without white space that does not start with a dash"}
   "^(?!-)[^\\x00\\s]+\\z"])

(def CreateBranchOptions
  (options
   [:name RefName]
   [:from {:optional true} SingleRev]
   [:track? {:optional true} :boolean]))

(def DeleteBranchOptions
  (options
   [:name [:and RefName
           [:re {:error/message "must be the name of a branch, not @{-N}"}
            "^(?!@\\{)"]]]
   [:force? {:optional true} :boolean]))

(def CountCommitsOptions
  (options
   [:rev Rev]))

(def AheadBehindOptions
  (options
   [:rev SingleRev]
   [:base SingleRev]))

(def AheadBehind
  [:map {:closed true}
   [:ahead [:int {:min 0}]]
   [:behind [:int {:min 0}]]])

(def SwitchOptions
  "Either `:branch` or `:detach` is required."
  (options
   [:branch {:optional true} RefName]
   [:detach {:optional true} SingleRev]))

(def CreateTagOptions
  (options
   [:name RefName]
   [:rev {:optional true} SingleRev]
   [:message {:optional true} Message]))

(def MergeOptions
  (options
   [:rev SingleRev]
   [:fast-forward {:optional true} [:enum :allow :only :never]]
   [:message {:optional true} Message]))

(def Merge
  [:map
   [:result [:enum :up-to-date :fast-forward :merged]]
   [:commit Commit]])

(def AbortMergeOptions (options))

(def CherryPickOptions
  (options
   [:rev SingleRev]
   [:mainline {:optional true} [:int {:min 1}]]
   [:record-origin? {:optional true} :boolean]))

(def AbortCherryPickOptions (options))

(def StashOptions
  (options
   [:message {:optional true} Message]
   [:untracked? {:optional true} :boolean]
   [:keep-index? {:optional true} :boolean]
   [:paths {:optional true} Paths]))

(def Stash
  "`:index` is the number in `stash@{0}`. It changes when stashes are added or
  removed. `:oid` does not."
  [:map
   [:index [:int {:min 0}]]
   [:oid Oid]
   [:subject :string]
   [:date :string]])

(def StashesOptions (options))

(def Stashes [:vector Stash])

(def StashApplyOptions
  (options
   [:index {:optional true} [:int {:min 0}]]
   [:staged? {:optional true} :boolean]))

(def StashDropOptions
  (options
   [:index [:int {:min 0}]]))

;; Remotes

(def RemoteName
  "The name of a configured remote, or a URL or path."
  [:re {:error/message "must be a name or URL that does not start with a dash"}
   "^(?!-)[^\\x00\\n]+\\z"])

(def CloneOptions
  (options
   [:url RemoteName]
   [:path Path]
   [:branch {:optional true} RefName]
   [:depth {:optional true} [:int {:min 1}]]
   [:bare? {:optional true} :boolean]))

(def FetchRefspec
  "`main`, `refs/pull/1/head` or `remote:local`. The form that forces (`+main`) is
  not allowed, because it can replace a local branch and lose its commits."
  [:re {:error/message "must be a name or remote:local, without a leading + or - and without white space"}
   "^(?![-+])[^\\x00\\s]+\\z"])

(def FetchOptions
  (options
   [:remote RemoteName]
   [:refspecs {:optional true} [:vector {:min 1} FetchRefspec]]
   [:prune? {:optional true} :boolean]))

(def FetchedRef
  "`:old-oid` is nil for a new ref, and `:new-oid` is nil for a pruned one."
  [:map
   [:ref :string]
   [:result [:enum :created :fast-forward :forced :pruned :tag-updated :up-to-date
             :rejected]]
   [:old-oid [:maybe Oid]]
   [:new-oid [:maybe Oid]]])

(def Fetched [:vector FetchedRef])

(def PushRefspec
  "`main`, `refs/tags/v1` or `local:remote`. The forms that force (`+main`) or
  delete (`:main`) are not allowed."
  [:re {:error/message "must be a name or local:remote, without a leading + or : and without white space"}
   "^(?![-+:])[^\\x00\\s]+\\z"])

(def PushOptions
  (options
   [:remote RemoteName]
   [:refspecs [:vector {:min 1} PushRefspec]]
   [:set-upstream? {:optional true} :boolean]
   [:force-with-lease {:optional true}
    [:map-of [:re {:error/message "must be the name of a branch"}
              "^(?!-)[^\\x00\\s:]+\\z"] Oid]]))

(def PushedRef
  "`:reason` is present when `:result` is `:rejected`."
  [:map
   [:from :string]
   [:to :string]
   [:result [:enum :created :fast-forward :forced :up-to-date :deleted :rejected]]
   [:reason {:optional true} :string]])

(def Pushed [:vector PushedRef])

(def PullOptions
  (options
   [:remote RemoteName]
   [:branch [:re {:error/message "must be the name of one branch"}
             "^(?![-+])[^\\x00\\s:]+\\z"]]
   [:fast-forward {:optional true} [:enum :allow :only :never]]))

;; Changes to the list of work trees

(def AddWorktreeOptions
  "Either `:branch`, `:new-branch` or `:detach` is required. `:from` goes with
  `:new-branch`."
  (options
   [:path [:and Path [:re {:error/message "must not start with a dash"}
                      "^(?!-)"]]]
   [:branch {:optional true} RefName]
   [:new-branch {:optional true} RefName]
   [:from {:optional true} SingleRev]
   [:detach {:optional true} SingleRev]))

(def RemoveWorktreeOptions
  (options
   [:path [:and Path [:re {:error/message "must not start with a dash"}
                      "^(?!-)"]]]))

;; Errors

(def ErrorKind
  [:enum
   :invalid-options
   :invalid-cwd
   :program-not-found
   :timeout
   :parse-failed
   :not-a-repository
   :no-work-tree
   :unsafe-repository
   :unknown-revision
   :no-commits
   :path-not-found
   :path-ignored
   :nothing-to-commit
   :conflict
   :already-exists
   :branch-in-use
   :not-merged
   :would-overwrite
   :not-fast-forward
   :operation-in-progress
   :no-identity
   :remote-not-found
   :remote-unavailable
   :access-denied
   :rejected
   :not-text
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
   [:timeout-ms {:optional true} :int]
   [:updates {:optional true} [:or Pushed Fetched]]])
