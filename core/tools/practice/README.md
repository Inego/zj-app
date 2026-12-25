# Pattern practice catalog

Run `./gradlew :core:generatePracticeCatalog` from the project root after changing
the scorer, structural pattern IDs, or catalog compiler. Commit the resulting
`core/src/main/resources/practice.catalog` with the change. Run
`./gradlew :core:verifyPracticeCatalog` to regenerate in memory and compare.
The verification also runs under `:core:check`. Both tasks use the JVM only.

## What compatibility means

A selection is supported if a winning hand scores every requested component
under one arrangement chosen by the engine. A higher tier replaces a lower
tier. Value Honor is cumulative, so a score of three sets satisfies requests
for one, two and three. Structural goals exclude situational bonuses.

The compiler enumerates four sorted melds and eyes, respecting the four-copy
limit. It introduces suits in first-use order and uses the seat wind first
because extra Value Honor sets can only satisfy more minimums. It tries legal
kong upgrades and different exposures. Scoring the fully exposed arrangement
identifies its fixed structural patterns. Once a combination has four examples,
the compiler can skip further examples of that combination. The scorer evaluates
the actual candidate again before any record is saved. Discard examples include
tiles that change the concealed-triplet tier of a competing arrangement.

Seven Pairs has two maximal non-limit goals, pure simple pairs and mixed
one-suit terminal pairs. The compiler scores examples of both. Thirteen
Terminals and Nine Gates each have a dedicated scoring example. Revisit these
examples and the symmetry reductions if new rules distinguish suits, winds,
or irregular hand types.

## File layout

1. Schema version and pattern IDs in bit order. Three extra bits encode Value
   Honor minimums of two, three and four.
2. SHA-256 of the scoring sources listed in the Gradle task, with LF endings.
3. Maximal scoring masks. Every supported selection is a subset of one of these.
4. One template per remaining line. Each starts with its complete scoring mask.
   Regular rows contain four meld codes (0–33 for triplet tile IDs, 34–54 for
   chow indices offset by 34), eyes, kong bits, exposure bits and a winning
   discard tile or -1 for a draw. Named rows use dedicated constructors.

The setup form reads only the header and index. The generation worker loads
the templates on demand, varies them, then scores the result again. The
reverse model still has a finite replay budget. A failed replay is a generation
failure and must not disable the selection.
