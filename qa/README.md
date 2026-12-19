Run only against approved staging accounts. Configure QA_BRAND_EMAIL, QA_BRAND_PASSWORD,
QA_MANAGER_EMAIL, QA_MANAGER_PASSWORD, QA_CREATOR_EMAIL and QA_CREATOR_PASSWORD as
GitHub environment secrets or process environment variables. Never commit their values.

The workflow is manual and serializes live scripts because authentication operations
can invalidate an earlier test session. JUnit/Testcontainers uses disposable databases.
The preservation fixture sends invalid ingestion to its isolated database, never staging.
Live checkout creates an unpaid staging transaction; profile edits restore original values.

case-manifest.json is the read-only test-source snapshot from 15 December 2026.
Only source-backed selectors and fresh live records count. Repeated methods, parameter
variants, supplementary N/A cases and mocked crawler checks cannot inflate the 121-ID floor.
The floor fails if fewer than 121 distinct BM04 cases have executed. This is a coverage
gate, not a claim that the present implementation already automates 121 cases.
Mocked external providers in isolated integration suites do not prove live acceptance.

The local configuration is uncommitted and unpushed. No GitHub Actions run exists for
these additions until the repository owner publishes and dispatches the workflow.
