# 0027: The scan service parses TypeScript with tree-sitter

- Date: 2026-11-22
- Decided by: owner
- Status: accepted

## Decision

The Java scan service reads TypeScript and JavaScript with **tree-sitter** through its official Java bindings (`io.github.tree-sitter:jtreesitter`).

## Options considered

1. **tree-sitter, Java bindings (chosen).** A real syntax tree, fast, and the code stays inside the Java worker. Needs native libraries in the image, and gives syntax only, no types.
2. The TypeScript compiler run through Node. Most accurate (imports and types resolve, so aliases and wrappers are followed), but adds Node to the scan image and is slower on large repos.
3. A hand-written tokenizer in Java. No dependencies, but more missed calls on unusual code.

## Versions and requirements (checked 2026-11-22)

- `jtreesitter` 0.27.0 on Maven Central, matching tree-sitter core **v0.27.2**. Uses Java's Foreign Function and Memory API, so it needs Java 22 or newer (the project builds with Java 27).
- Grammar: `tree-sitter-typescript` **v0.23.2** (the `typescript` and `tsx` dialects). Built with grammar ABI 14; core v0.27.2 accepts ABI 13 to 15.
- Native libraries (the core and each grammar) are compiled from the pinned sources: by a script for local development, and in a build stage of the scan service's Docker image.

## Consequences (Claude's notes)

- Syntax only: an alias such as `const customers = stripe.customers` needs the scanner's own tracking of variables within a file. Calls through wrapper functions in other files are missed (the false-negative risk in `plan.md` Stage 4).
- The same parser can read the SDKs' JavaScript to generate the method tables (`research/sdk-endpoint-tables.md`).
