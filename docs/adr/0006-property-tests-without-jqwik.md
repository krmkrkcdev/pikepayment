# ADR 0006: Property-based tests on plain JUnit

**Status:** accepted

## Context
The plan named jqwik. It is in maintenance mode, was built on JUnit Platform 1.x while this project runs JUnit 6, and since 1.10 its author asks that it not be used with AI coding agents. This project is written with the help of one, so that wish is respected.

## Decision
Random input from a seeded `java.util.Random` inside ordinary JUnit tests. The seed is part of the test name or message, and `-Dproperty.seed=N` repeats a run.

## Consequences
No automatic shrinking of a failing example. The tests keep their examples small and print them instead.
