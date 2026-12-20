# AuthMe registration on Canvas 26.4.1

AuthMe 6.0.1-b2770 declares Folia support. This check covers an intermittent failure after a successful first registration. Count this separately from legacy plugin admission.

## Why a saved account could look missing

In the unmodified plugin the availability check caches a missing account as an empty optional. On a successful database insert, `CacheDataSource.saveAuth(PlayerAuth)` asks Guava to refresh that key. AuthMe reloads the row asynchronously. Until the reload completes, the login worker can still read the cached miss and tell the new player the account does not exist. The player can sign in after a restart because the row is already in storage.

[AuthRegistration](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/AuthRegistration.java) uses the same reviewed AuthMe loader fingerprint as the proxy configuration adapter. In the successful insert branch only, it changes the single `LoadingCache.refresh(Object)` call to `invalidate(Object)`. AuthMe's next lookup loads the row through its own cache loader. This can put a database read on the calling worker. No new wait between region owners is introduced. Failed saves, other cache refreshes, password verification, sign-in policy and session handling are unchanged.

The adapter ignores unreviewed builds. The reviewed class must match its expected path and contain exactly one matching call in the target method. [AuthRegistrationTest](../../canvas-server/src/test/java/io/papermc/paper/sugarcane/compat/AuthRegistrationTest.java) holds a synthetic reload open to reproduce the stale lookup without relying on thread timing. The same test checks a failed insert and an unrelated refresh.

## Reproduce

Use the [isolated AuthMe commands](README.md#authme-and-worldguard-proxy-settings-on-2641) with the pinned [archives and libraries](auth.json). Run the default command three times with separate empty output locations, then run `--explicit` and `--flags` separately. Keep the test worlds private.

[check_auth.py](check_auth.py) requires caching and asynchronous work to remain enabled. Both clients must attempt the protected command. The successful player must receive the matching reply and lose access after logout. A guest who cancels registration must never reach the handler. With `--explicit`, both players must be denied after registration until the member signs in separately after restart. The client also records whether AuthMe sent its English unknown-account error, without recording the full chat or password.

## Observations

Two fresh controls before the change produced one successful immediate login and one unknown-account error. The latter player could sign in after restart. The three earlier trials in the compatibility README used a different server build.

With the adapter, all three fresh registrations signed in immediately under the default policy. All three repeat logins succeeded after restart. In the explicit-login trial the member stayed signed out after registering and successfully signed in through the next pre-join dialog. Across those eight player boots there were 30 protected command attempts, seven authenticated executions and no guest or post-logout executions. Two further boots with no clients verified the independent BungeeCord and Velocity reports. All ten boots used four region workers and stopped cleanly.

These tests use a local database in disposable worlds. They do not establish production behavior for remote databases, premium accounts or real proxy traffic.
