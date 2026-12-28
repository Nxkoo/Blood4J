# Scalar branch if-conversion (explicit opt-in)

The optional **scalar-branchless-v1** profile accepts the same Java language subset and exports the same ABI as **scalar-v1**. It changes code generation only. The default remains scalar-v1; read-only-bytes-v1 is unchanged.

Use it through the same CLI, for example:

    ./gradlew :reverse:run --args='export --source Choice.java --class Choice --profile scalar-branchless-v1 --output choice.blood'

The Java API accepts JavaToBlood.Profile.SCALAR_BRANCHLESS_V1.

An eligible short, complete if/else chain must assign the same attributed int or long local once in every arm. Conditions and all candidate values must be provably total scalar expressions: primitive literals, scalar local/parameter reads, wraparound integer or boolean operations, comparisons, casts and Java-masked shifts. Masks preserve first-true priority, even for overlapping predicates. The emitter never speculates division/remainder, calls (including internal helpers), field/array reads, mutation, allocation or unrecognized expressions. It falls back to ordinary Java control flow whenever eligibility is not established. This conservative gate intentionally refuses some expressions that could be mathematically safe on particular inputs.

Branch elimination is a performance alternative, not a universal optimization. It can improve unpredictable branches, but computing multiple safe candidates can cost more in other loops, and changed code layout may affect neighboring methods. Benchmark the exact workload against the default profile and warmed HotSpot before choosing it. No throughput or startup guarantee is made.

Unit and native qualification (:reverse:test :reverse:nativeTest) verify deterministic selection, unchanged default and byte profiles, fallback source equality, mask priority, signed shifts/overflow/narrowing, and that a deliberately nonterminating helper is not speculatively called when another arm is selected. Native differential tests use identical Java source and actual Blood executables.
