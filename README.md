# CrashProof

CrashProof stops a Spring Boot checkout process at three points and
retries the same synthetic ₹500 order in a fresh JVM. It checks that
PostgreSQL holds one paid order and one matching charge, and that the
retry succeeds.

The original checkout charged ₹500 twice after a crash between payment
and saving the payment ID. A second failure left the order paid but
rejected the retry after a lost confirmation. The
[evidence log](docs/evidence-log.md) records both failures and their fixes.

## Run the tests

Use JDK 21 and a running Docker engine in the same environment. The Maven
Wrapper downloads Maven on the first run. On Linux, install `unzip` so the
wrapper can verify the pinned ZIP archive.

From the repository root in PowerShell with Java and Docker in Ubuntu WSL, run

```powershell
wsl.exe -d Ubuntu -- sh ./mvnw test
```

From a Linux shell in the repository, run `sh ./mvnw test`.

The [test setup](src/test/java/dev/crashproof/TestServices.java) starts a
disposable PostgreSQL 17 database and a local fake payment server. No
external database, payment credentials or customer data is needed.

## View the recovery timelines

After running the full suite, open `target/crashproof/index.html` in a
browser with JavaScript enabled. The report works offline. Select a crash
point at the top to see the timeline, rule results and IDs for that run.

Under **After payment**, select **Broken checkout** or **Fixed checkout**.
Both runs stop after the first ₹500 charge commits. Both retries exit
successfully. The payment records reveal the difference.

| Checkout | Payment requests | Charges | Total charged | Payment ID on the order |
| --- | ---: | ---: | ---: | --- |
| Broken, without a key | 2 | 2 | ₹1,000 | Second payment |
| Fixed, using the order ID as the key | 2 | 1 | ₹500 | Original payment |

The [unkeyed client](src/test/java/dev/crashproof/support/UnkeyedPaymentClient.java)
runs only in the broken sample's two child JVMs. Each sample uses a
separate synthetic order. The broken sample's JUnit test passes only
when it reproduces the two distinct charges. Its timeline shows the
three failed business rules. The fixed test still requires one charge.

The fixed checkout covers all three crash points.

| Crash point | What the retry does | Payment requests across both attempts |
| --- | --- | --- |
| Before payment | Resumes the pending order and makes the first charge | 1 |
| After payment | Sends the same key and recovers the original charge | 2 |
| After saving PAID | Returns the payment ID saved on the order | 1 |

**Replay timeline** steps through six recorded events at a fixed pace.
The displayed times are actual offsets from the first JVM launch. The
test observes the crash when that JVM exits and records the restart when
it launches the retry. Switching scenarios stops playback. **Run details**
shows the synthetic order ID and the payment IDs for the selected run.

`OrderCrashTest` clears the previous report when it starts. The report
includes only retries verified in that invocation. Running a single retry
test produces a single scenario. Check JUnit output for failures. Maven
`clean` removes the report and Git ignores it.

## Sample checkout

The [checkout test](src/test/java/dev/crashproof/OrderCheckoutTest.java)
uses a fresh synthetic order ID and 50,000 paise (₹500).

1. Spring commits a `PENDING` order with no payment ID.
2. The fake service records the charge and returns a payment UUID over HTTP.
3. Spring saves the UUID and marks the order `PAID` in a second transaction.

The test reads both tables and expects one paid order and one charge with
matching order IDs, payment IDs and amounts.

## Verify crash recovery

Run the [crash tests](src/test/java/dev/crashproof/OrderCrashTest.java)
from PowerShell with Ubuntu WSL.

```powershell
wsl.exe -d Ubuntu -- sh ./mvnw '-Dtest=OrderCrashTest' test
```

JUnit keeps PostgreSQL and the fake payment server running while a child JVM
performs checkout. Each test uses a fresh synthetic order. Only the
[test launcher](src/test/java/dev/crashproof/support/CheckoutProcess.java)
can halt the child. It logs the crash point and order ID, plus the payment
UUID if available, then calls `Runtime.halt(137)`.

JUnit verifies the log marker and exit code 137, then reads PostgreSQL.
It starts a fresh JVM with the same order ID and amount, disables crash
injection and checks that the retry exits with code 0.

| Crash point | Before retry | After retry in the fixed checkout |
| --- | --- | --- |
| After the order commits, before payment | `PENDING`, no payment ID, zero charges | `PAID`, one ₹500 charge with a matching payment ID |
| After payment, before saving the payment ID | `PENDING`, no payment ID, one ₹500 charge | `PAID`, still one ₹500 charge with the original payment ID |
| After saving `PAID`, before returning success | `PAID`, one matching ₹500 charge | Checkout returns the saved payment ID and leaves the order and charge unchanged |

For a `PENDING` order, checkout uses the order ID as the payment
idempotency key. If the fake service already recorded the charge, it
returns the original payment UUID. For a `PAID` order, checkout returns
the UUID saved in PostgreSQL without calling the fake service again.
Both paths reject a changed amount before sending a payment request.
The checkout tests count requests per order to verify this behavior.

A separate control verifies that checkout without a crash exits with code 0
and creates one paid order with one matching charge.

## Fake payments

The [fake service](src/test/java/dev/crashproof/support/FakePaymentServer.java)
runs only in tests and listens on a random port on `127.0.0.1`. A synthetic
`POST /charges/ORD-001` with the plain text body `50000` represents ₹500
in paise. The service commits a row to `charges` before responding with
HTTP 201 and the payment UUID.

Rolling back the caller's transaction leaves the charge intact. PostgreSQL
enforces uniqueness on `charges.idempotency_key`. A repeated `Idempotency-Key`
with the same order ID and amount returns the original HTTP 201 response.
Reusing a key with a different order or amount returns HTTP 409.

The [fake payment tests](src/test/java/dev/crashproof/FakePaymentServerTest.java)
also send requests without a key to demonstrate the original failure mode.
Each unkeyed request creates a new charge.
