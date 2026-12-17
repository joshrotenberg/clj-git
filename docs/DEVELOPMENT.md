# Development

Needs `git`, `bb`, the Clojure CLI and `clj-kondo` on the path.

```bash
bb ci
```

This runs every check. The parts are `bb fmt-check`, `bb lint`, `bb test`
(Babashka), `bb test-config` (the same tests with unusual git settings) and
`bb jvm-test`. `bb fmt` formats the sources.

## Layout

| Path | Content |
|---|---|
| `src/clj_git/core.clj` | Public API |
| `src/clj_git/schema.clj` | Contracts as data |
| `src/clj_git/impl/process.clj` | Process execution |
| `src/clj_git/impl/error.clj` | Error construction and classification |
| `src/clj_git/impl/redact.clj` | Credential removal |
| `src/clj_git/impl/check.clj` | Option checking |
| `src/clj_git/impl/args.clj` | Pure argument construction |
| `src/clj_git/impl/parse.clj` | Pure parsers |
| `examples` | Programs that use the library, run by `examples_test.clj` |
| `test/clj_git/test_repo.clj` | Temporary repositories |
| `test/clj_git/contract.clj` | Assertions for results and errors |

## Tests

Tests run against temporary repositories and need no network. They pass
`clj-git.test-repo/env` in `:env`, which replaces the user's git configuration
and fixes the author and dates.

Set up state with `repo/sh`, which runs git directly, and verify with it too.
That way a test does not depend on the library to check itself.

JVM Clojure imports `java.lang` into every namespace and Babashka does not
report the conflict, so run both suites.

`damage_test.clj` records the output of real git processes, damages it at random
and runs the operation again on the result. Add new operations that read output
to its list. When a parser becomes stricter, also add valid output that is
unusual, because the damage cannot show that a parser refuses too much.

## Workflow

Work on a branch with conventional commit messages. `bb ci` must pass before a
merge to `main`. Record the change in [JOURNAL.md](../JOURNAL.md).
