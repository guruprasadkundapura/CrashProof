# CrashProof

**[Open the live demo](https://crashproof-demo.incredible-dirt.workers.dev/)** · [Run locally](#run-locally) · [Codex evidence pack](docs/codex-evidence-pack.md) · [CI run #6 · 25 tests passed](https://github.com/guruprasadkundapura/CrashProof/actions/runs/50358881927)

A ₹500 checkout crashes after the payment commits but before the order
saves the payment ID. The retry succeeds. **Was the customer charged twice?**

CrashProof stops a Spring Boot checkout at three points, retries the same
synthetic order in a fresh JVM and checks what PostgreSQL actually committed.
In the after-payment case, both versions finish with a paid order. Only the
version that reuses the order ID as an idempotency key keeps the total at ₹500.

[![Two after-payment runs. Without a key the retry charges again for a total of ₹1,000. With the order ID as key it reuses the original payment for a total of ₹500.](docs/after-payment.svg)](https://crashproof-demo.incredible-dirt.workers.dev/)

## Compare the retries

1. Open the [demo](https://crashproof-demo.incredible-dirt.workers.dev/) and choose **After payment → Broken checkout**.
2. Select **Replay timeline**. After **JVM crashed** and **Checkout restarted**, look for **Second charge created**. **Run details** shows two different payment IDs.
3. Select **Fixed checkout** and replay. Look for **Original payment recovered**. The fake service received a second request but returned the first payment ID.

| After payment | Requests | Charges | Total | Payment ID on the order | Rules passed |
| --- | ---: | ---: | ---: | --- | ---: |
| Broken checkout | 2 | 2 | ₹1,000 | Second payment | 1/4 |
| Fixed checkout | 2 | 1 | ₹500 | Original payment | 4/4 |

The hosted page replays four recorded test runs from
[GitHub Actions #3](https://github.com/guruprasadkundapura/CrashProof/actions/runs/50349894230).
Playback advances at a fixed pace. The timestamps show measured offsets from
JVM launch. The page accepts no uploads and starts no processes. Run the
tests locally to produce new results.

## Run locally

Use **JDK 21**, **Docker** with a running engine, and **unzip** in the same
Linux or Ubuntu WSL environment. The Maven Wrapper downloads Maven on first
use. The first build also needs network access for dependencies and container
images. Testcontainers starts PostgreSQL 17. The test suite starts the fake
payment service on a random loopback port.

From the repository root, run one of these commands.

**Linux or Ubuntu WSL shell**

```sh
sh ./mvnw test
```

**Windows PowerShell with Java and Docker in Ubuntu WSL**

```powershell
wsl.exe -d Ubuntu -- sh ./mvnw test
```

Open `target/crashproof/index.html` in a browser with JavaScript enabled.
It works offline. The full suite produces the three fixed scenarios and
the broken after-payment comparison. To run only the crash and control tests,
use `sh ./mvnw -Dtest=OrderCrashTest test` in Linux or WSL.

**Why a green suite includes a broken checkout.** The
[broken sample](src/test/java/dev/crashproof/support/UnkeyedPaymentClient.java)
is a deliberate control. Its test passes only if the retry creates two
distinct charges. The fixed test requires exactly one charge and the
original payment ID. Each test starts with a fresh synthetic order.

## How the crash works

```text
JUnit 5 parent ── launches ──► Spring Boot JVM 1 ── halt(137)
              └── retries ───► Spring Boot JVM 2 ── exit 0

Both checkout JVMs use the same services
  ├── JDBC ──► PostgreSQL / orders
  └── HTTP ──► fake payment server ──► PostgreSQL / charges
```

The [test harness](src/test/java/dev/crashproof/CheckoutHarness.java) keeps
[PostgreSQL and the fake service](src/test/java/dev/crashproof/TestServices.java)
alive while the [child process](src/test/java/dev/crashproof/support/CheckoutProcess.java)
logs the selected marker, flushes its output and calls `Runtime.halt(137)`.
JUnit verifies the exit code, marker and committed rows before launching
the retry with the same order ID and amount and crash injection disabled.

| Crash point | Durable state before retry | Fixed retry |
| --- | --- | --- |
| Before payment | `PENDING`, no charges | Resume the order and charge once. |
| After payment | `PENDING`, one charge, no payment ID on the order | Send the same key and recover the first payment ID. |
| After saving `PAID` | `PAID`, one matching charge, confirmation lost | Return the saved ID without another payment request. |

The [order repository](src/main/java/dev/crashproof/order/OrderRepository.java)
commits the pending order and the paid update in separate transactions.
The [fake server](src/test/java/dev/crashproof/support/FakePaymentServer.java)
commits a charge independently before replying. A checkout rollback cannot
undo that charge. PostgreSQL enforces a unique payment key. Reusing a key
with a different order or amount returns HTTP 409. The checkout also rejects
amount changes before calling the service.

## Generated JUnit test

When the [crash tests](src/test/java/dev/crashproof/OrderCrashTest.java)
verify the unkeyed double charge, the
[generator](src/test/java/dev/crashproof/JUnitTestGenerator.java) writes
`target/crashproof/DoubleChargeReproTest.java` beside the report.
The [template](src/test/resources/double-charge-test.java.template) uses the
project's `CheckoutHarness`, creates a fresh order and asserts **one**
committed charge. This assertion is designed to fail on the broken sample.

The generated source stays outside Maven's test tree. The
[workflow](.github/workflows/ci.yml) tests the generator and uploads only
the HTML report. Each invocation of `OrderCrashTest` clears its previous
outputs. Running only fixed scenarios leaves no reproducer.

## Scope and evidence

CrashProof exercises one built-in checkout, one crash per run and one
sequential retry. It uses synthetic orders and fake payments throughout.
Concurrent retries, payment-provider outages and arbitrary applications
are outside this experiment.

The [Codex evidence pack](docs/codex-evidence-pack.md) connects decisions
to tests, commits and CI runs. The [experiment log](docs/evidence-log.md)
records the original failures, the fixes and the checks that followed.
