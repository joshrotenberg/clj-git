# Design

clj-git and clj-gh follow the same conventions. Change them in both.

## Calls

- An operation is a function of one options map. There is no global state and
  no dynamic configuration.
- Option schemas are closed. An unknown key is an `:invalid-options` error, so
  a misspelled option cannot be ignored.
- Options are checked before a process starts.
- Functions that change something end in `!`.
- Predicate keys end in `?` and hold booleans.
- The type of a result does not depend on an option's value.

## Results

- Results are maps, vectors, strings, numbers, booleans and keywords. They
  survive a round trip through `pr-str` and `clojure.edn/read-string`.
- `nil` means that there is no value. A missing key means that the operation
  did not ask for it. An empty collection means that there are no items.
- Dates are ISO 8601 strings, which keep the original offset.
- Names are unabbreviated: `:oid` is a full object id.

## Paths

Planned for the inspection operations: every path in an option or a result is
relative to the top of the work tree, whatever `:cwd` is, and is literal. The
output of one operation can then be the input of another.

## Processes

- Arguments are vectors. No shell is involved.
- Standard input is empty unless an operation sends something, and
  `GIT_TERMINAL_PROMPT=0`, so git cannot wait for a person. Credential helpers
  and SSH agents work as usual.
- `LANGUAGE=C` keeps messages untranslated for error classification. `LC_ALL`
  is not set, because hooks inherit it and it would change their character set.
- With an explicit `:cwd`, inherited variables such as `GIT_DIR` and
  `GIT_INDEX_FILE` are removed. Git sets them for hooks, and they would take
  priority over `:cwd`. Without `:cwd` they apply as they do for git.
- Input and output are UTF-8. Bytes that are not valid UTF-8 are replaced.

## Errors

- Errors are exceptions, because most callers cannot continue without the
  result. The data matches `ErrorData` in the schema namespace.
- `:type` identifies the library and `:kind` the category. Classification uses
  the exit status and stderr. An unrecognized failure is `:command-failed`.
- Passwords and tokens in URLs are removed from error messages and data.
- Problems with options name the key and the expected schema, not the value.

## Contracts

- Schemas are Malli syntax in plain data, without a dependency on Malli.
- A small checker in `impl/check.clj` interprets the subset that options use. A
  property test compares it with Malli for every options schema.
- Public functions carry `:malli/schema` metadata.

## Duplication between the libraries

The checker, process runner and error builder exist in both libraries. They
stay separate until the copies show which parts are the same.
