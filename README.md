# CrashProof

CrashProof checks whether one order results in exactly one charge when
a Spring Boot checkout process dies after payment. It retries the same
synthetic ₹500 order in a fresh JVM and checks the committed PostgreSQL rows.

The original checkout charged ₹500 twice. Checkout now sends the order ID
as an idempotency key so the fake payment service can return the original
payment UUID on retry. The [evidence log](docs/evidence-log.md) records
the results before and after this change.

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

## Sample checkout

The [checkout test](src/test/java/dev/crashproof/OrderCheckoutTest.java)
uses a fresh synthetic order ID and 50,000 paise (₹500).

1. Spring commits a `PENDING` order with no payment ID.
2. The fake service records the charge and returns a payment UUID over HTTP.
3. Spring saves the UUID and marks the order `PAID` in a second transaction.

The test reads both tables and expects one paid order and one charge with
matching order IDs, payment IDs and amounts.

## Verify the crash and retry

Run the [retry test](src/test/java/dev/crashproof/OrderCrashTest.java)
from PowerShell with Ubuntu WSL.

```powershell
wsl.exe -d Ubuntu -- sh ./mvnw '-Dtest=OrderCrashTest#retryAfterPaymentCrashChargesOrderOnlyOnce' test
```

JUnit keeps PostgreSQL and the fake payment server running while a child JVM
performs checkout. Each test uses a fresh synthetic order. Only the
[test launcher](src/test/java/dev/crashproof/support/CheckoutProcess.java)
can halt the child. It writes the order ID and payment UUID to a temporary
log just before calling `Runtime.halt(137)`.

| Checkpoint | Child exit | Order status | Payment ID on order | Committed charges |
| --- | --- | --- | --- | --- |
| Normal checkout (separate control) | 0 | PAID | Matches the charge | 1 |
| First attempt crashes after payment | 137 | PENDING | NULL | 1 |
| Fresh JVM retries the same order | 0 | PAID | Matches the original charge | 1 |

JUnit matches the first child's logged payment UUID to the committed charge.
It then launches a second JVM with crash injection off, using the same order
ID and amount. Checkout can resume only a `PENDING` order with the original
amount. The retry calls the fake payment service again with the same key.
The test requires one committed charge and verifies that the paid order
references the original payment UUID.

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
