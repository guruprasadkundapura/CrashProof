# CrashProof

CrashProof is a solo Codex build challenge entry due **4 January 2027**.
The goal is to show how a Spring Boot order flow behaves when the process
dies between steps and the same request is retried.

## Working agreement

- Before writing code, explain the proposed change, how to test it and the
  expected result. Wait for the user's approval. Stay within the approved plan.
- Make one small change at a time. Run the relevant tests after each change.
  Report what ran, what passed or failed, and what remains untested or uncertain.
- Suggest a short commit message for each change. Record the work in
  [the evidence log](docs/evidence-log.md) using actual results.

## Scope and safety

- Use Java 21, Spring Boot, PostgreSQL, JUnit 5, Testcontainers and a fake
  payment service. Keep the web page simple. Use GitHub Actions for CI.
- Keep the project small. No logins, Kafka or unrelated features.
- Use synthetic orders and fake payments only. Never use real payment
  services, payment credentials or customer data.
- The hosted demo may run only built-in sample flows. Never accept or run
  uploaded code. Keep the crash confined to the disposable order process.

## Build order

1. Reproduce a double charge with one order flow and one crash point.
   The test must assert one successful charge and fail because it finds two.
2. Add idempotency. Make the same test pass without weakening its assertions.
3. Run three crash points automatically and check business rules after retry.
4. Show a timeline on a simple web page, then add hosting and CI.
5. Attempt JUnit test generation only if the core demo works by
   **28 December 2026**. Otherwise skip it and protect the submission date.
