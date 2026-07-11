# ADR 0001: S02 secure and Proto storage dependencies

- Status: Accepted
- Date: 2026-07-11

## Context

The dependency table names DataStore Proto but omits the Protocol Buffers code
generator/runtime. Step S02 also explicitly requires `EncryptedSharedPreferences`
and an instrumented backup assertion, while their AndroidX artifacts are absent
from that table. Implementing those acceptance criteria without the corresponding
artifacts is not possible.

## Decision

Add only the dependencies directly required by S02:

- Protocol Buffers Gradle plugin, compiler, and lite runtime for the settings schema.
- AndroidX Security Crypto for an encrypted API-key store isolated from DataStore.
- AndroidX Test Core/JUnit and JUnit 4 for the required device test.
- OkHttp MockWebServer, from the already approved OkHttp family, for probe tests.

Application code continues to use the chapter 3 runtime stack. No vendor-specific
provider SDK or networking abstraction is introduced.

## Consequences

The build has a small additional code-generation step. Security Crypto currently
has a deprecation notice, but it is retained because S02 explicitly requires its
`EncryptedSharedPreferences` implementation. A future ADR may migrate key storage
to Android Keystore directly without changing `ApiKeyStore` callers.
