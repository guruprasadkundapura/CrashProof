# CrashProof · Codex evidence pack

[Open the demo](https://crashproof-demo.incredible-dirt.workers.dev/) · [Run locally](../README.md#run-locally) · [Experiment log](evidence-log.md) · [Working agreement](../AGENTS.md)

**Can a successful retry still charge a customer twice?** Yes. A ₹500 order
ended up marked `PAID` with ₹1,000 in committed charges. After the fix,
the retry reused the first payment ID and the total stayed at ₹500.
Both retries exited successfully. The difference was visible in PostgreSQL.

The development record below covers 13–18 December 2026 through
[commit `f9ebad1`](https://github.com/guruprasadkundapura/CrashProof/commit/f9ebad13ff4cef7464d353778753b68e9a0920a8).
The public demo replays the four scenarios from
[CI run #3](https://github.com/guruprasadkundapura/CrashProof/actions/runs/50349894230).
[CI run #6](https://github.com/guruprasadkundapura/CrashProof/actions/runs/50358881927) also tested the JUnit source generator added later.

## Who made the decisions

The developer chose one Spring Boot flow, fake payments and a fixed order of
work. The first milestone required a failing **one-charge** assertion before
any fix. The core demo had to work before JUnit generation could start.
The developer approved the proposed changes in stages and separately approved
publishing the static report.

Codex helped design the process boundary, edited the Java and SQL, ran focused
tests and full builds, and used the browser and GitHub Actions to check
the result. The [project instructions](../AGENTS.md) kept the crash in the
child JVM and restricted the demo to built-in scenarios.

## Lifecycle and Codex capabilities

| Stage | What Codex did and why | Evidence |
| --- | --- | --- |
| Scope and baseline | Started with a normal checkout. Tested rollback separately to establish which writes survive the caller. | [Planning and controls](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L20-L29) · [Fake payment tests](../src/test/java/dev/crashproof/FakePaymentServerTest.java) |
| Reproduce | Launched the checkout in a child JVM. Matched its crash marker to a committed payment, then retried the pending order in a fresh JVM. | [First failure](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L30-L34) · [Process launcher](../src/test/java/dev/crashproof/support/CheckoutProcess.java) |
| Fix and retest | Tested the fake service first, then added the order ID to the HTTP request. This isolated the missing key at the caller. | [Retest](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L35-L37) · [Payment client](../src/main/java/dev/crashproof/payment/PaymentClient.java) |
| Expand coverage | Added crashes before payment and after saving `PAID`. The second exposed a lost confirmation despite a correct balance. | [Failure and recovery](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L38-L43) · [Order repository](../src/main/java/dev/crashproof/order/OrderRepository.java) |
| Make results visible | Rendered six events per verified retry. Checked one-scenario runs, switching, replay and the broken/fixed comparison in a browser. | [Browser checks](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L44-L52) · [Report builder](../src/test/java/dev/crashproof/RecoveryReport.java) |
| Build and publish | Ran Maven on GitHub Actions, checked the downloaded archive and compared the public HTML with the uploaded file. | [Workflow](../.github/workflows/ci.yml) · [Deployment checks](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L53-L59) |
| Refine the demo | Measured mobile event positions, rejected smooth scrolling after a late event and checked desktop playback for unwanted movement. | [Measurements](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L60-L66) · [Replay fix](https://github.com/guruprasadkundapura/CrashProof/commit/d5b0ebe4c3930a1322bb3077181c57ba2349d503) |
| Refactor and generate | Extracted a reusable test harness. Added a template for the verified duplicate charge and checked that a later run of only fixed checkouts cleared the old file. | [Generation checks](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L67-L71) · [Generator tests](../src/test/java/dev/crashproof/JUnitTestGeneratorTest.java) |

## Three findings that changed the implementation

### 1. Put the key on the request

All nine fake payment tests passed after the service learned to recognize
idempotency keys. The checkout retry still created **two charges**. Inspecting
the client showed that it never sent a key. The fix sent the same order ID on
both attempts. The retry then returned the first payment ID.

The [log for steps 1E and 2](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L33-L37)
records the same file hash for `OrderCrashTest.java` before and after the fix.
The [first commit](https://github.com/guruprasadkundapura/CrashProof/commit/a932d72829b50ed8f3e2d07c7b1b2d82d756afdc)
already includes the fix. The [unkeyed sample](../src/test/java/dev/crashproof/support/UnkeyedPaymentClient.java)
preserves the failure as a repeatable control.

### 2. Check the response as well as the balance

When the crash moved past the `PAID` commit, PostgreSQL already held one
correct charge and a matching order. The retry still exited **1**. It treated
a paid order as invalid. Returning the saved payment ID for the same order
and amount restored the response. Only one payment request was made across
both attempts. A changed amount is still rejected.

### 3. Measure the active event during playback

At 390 × 844, the restart row still ended at 931 pixels when the next
event began during a smooth-scroll experiment. The revised page brings
the active event into view immediately on narrow screens. The final row
ended at 832 pixels. All four desktop replays kept their original scroll
position. These checks used browser viewport emulation. Physical phones
remain untested.

## Model and reasoning effort

The [original 52 entries](https://github.com/guruprasadkundapura/CrashProof/blob/f9ebad13ff4cef7464d353778753b68e9a0920a8/docs/evidence-log.md?plain=1#L20-L71) identify **Codex (GPT-6)**.
The per-task reasoning-effort setting was unavailable and is recorded as
**Unknown** throughout. There is no verified history of effort-level changes
or comparisons between models.

Codex was useful where one question crossed several files. For example, a
duplicate charge could originate in the Java client, the HTTP service or the
database constraint. Testing the service separately narrowed the change to
the caller. Once a scenario was understood, JUnit and SQL supplied the
repeatable checks. Generating the regression test uses a local template
and needs no model call.

The developer asked for one small change per approval. These checks
determined when to move to the next change.

| Question | How the work was scoped | Evidence needed to proceed |
| --- | --- | --- |
| Did the payment survive a real process exit? | Check the crash alone before enabling retry. | Exit 137, the expected marker, one committed payment and a pending order with no payment ID. |
| Did the fix preserve the original test? | Rerun the failing method, compare the test file hash, then run the suite. | The same assertion passes with one charge and the original payment ID. |
| Did the browser change help? | Try one narrow viewport first, then exercise all four scenarios on mobile and desktop. | Each active row is visible in time and the totals stay unchanged. |
| Should the reproducer run in normal CI? | Keep generated Java under `target/` and test the generator separately. | The broken checkout emits one source file. Running only fixed scenarios leaves none. |

## Verify the result

### Compare the payment records

From the repository root with [JDK 21 and Docker](../README.md#run-locally),
run the two after-payment cases together. This writes a report for just
those scenarios.

```sh
sh ./mvnw -B -ntp '-Dtest=OrderCrashTest#unkeyedRetryAfterPaymentCrashDemonstratesDoubleCharge+retryAfterPaymentCrashChargesOrderOnlyOnce' test
```

Both JUnit cases should pass. Open `target/crashproof/index.html` and compare
**Run details**. The broken sample must exhibit two different payment IDs.
The fixed sample must keep the original ID. Run `sh ./mvnw test` to restore
all four scenarios.

[Run #6](https://github.com/guruprasadkundapura/CrashProof/actions/runs/50358881927) passed **25 tests**
with zero failures, errors or skips. These included six checkout crash and
control tests and three generator tests. The generated Java source is
outside Maven's default test tree and is excluded from that count.

The [CI workflow](../.github/workflows/ci.yml) retains the HTML artifact
for seven days. The test sources, commands and [dated log](evidence-log.md)
remain available after the artifact expires.

### Check the saved assertions

In a clone with full history, run the following commands from the repository
root. Compare the first output with steps 1E and 2, and the second with
steps 3B and 3C in the [log](evidence-log.md). The hashes identify the
committed test files. The pre-fix observations come from the experiment log.

```sh
git rev-parse a932d72:src/test/java/dev/crashproof/OrderCrashTest.java
git rev-parse fc7b93b:src/test/java/dev/crashproof/OrderCrashTest.java
```
