# V1 User Guide

## Setup

Use JDK17. Build the frontend with pnpm install --frozen-lockfile and pnpm run build, then package the backend using mvnw.cmd -DskipTests package (Linux: ./mvnw). Run the resulting JAR. Keep the working directory and APP_STORAGE_ROOT stable: relative H2 paths otherwise point to a different development database.

Open http://127.0.0.1:3316/. Fresh databases initialize admin/admin and require a password change; existing credentials are preserved. Production requires a dedicated MySQL metadata database, persistent driver storage, independent APP_CRYPTO_KEY and APP_JWT_SECRET, and HTTPS. Follow DEPLOYMENT.md.

## Admin workflow

Select a built-in JDBC driver or upload a trusted vendor JAR. Configure a target data source, save, explicitly test the connection and inspect live table/column metadata. Create a machine token bound to that source, JSON input plugin, exact physical tables and required operations. Store the one-time token in your platform secret store. Ordinary USER accounts cannot issue tokens in V1.

The metadata database stores gateway configuration; target databases store business rows. Tables must already exist. Field mapping and calculations happen upstream. Prefer REQUIRE_TRANSACTION for writes. Driver uploads execute trusted code and are not sandboxed.

## API examples

Send POST /api/v1/data with Authorization: Bearer <machine-token> and Content-Type: application/json. Do not use an admin session JWT as a machine token.

Assume demo_records already has integer primary key id, text name and numeric score:
```json
{"operation":"INSERT","table":"demo_records","rows":[{"id":1001,"name":"Example","score":"92.5"}]}
```
```json
{"operation":"SELECT","table":"demo_records","columns":["id","name","score"],"where":[{"column":"id","op":"eq","value":1001}],"limit":100}
```
```json
{"operation":"UPDATE","table":"demo_records","values":{"score":"95.0"},"where":[{"column":"id","op":"eq","value":1001}]}
```
```json
{"operation":"DELETE","table":"demo_records","where":[{"column":"id","op":"eq","value":1001}]}
```

DELETE is physical. UPDATE/DELETE require nonempty conditions, which may still match many rows. UPDATE cannot change primary/generated columns. INSERT rows in one batch must have the same fields. Conditions support AND with eq/in/isNull/isNotNull; raw SQL is rejected. SELECT requires explicit columns, defaults to100 and caps at1000 rows; no JOIN, sort or pagination DSL. See openapi.yaml for exact response schemas. requestId is tracing, not idempotency.

## Workflow-platform HTTP node

This demo is ADMIN-mediated business-user onboarding, independent of any workflow platform. HTTP nodes are an optional client; do not assume platform-specific variable syntax. Connect input/business node → JSON mapping node → HTTP node → result branch.

Use POST https://your-domain/api/v1/data, bind the machine token from a secret into Authorization (Bearer plus one space), set Content-Type application/json, and bind the mapping output as a JSON object. For the original score-shaped example:
```json
{"operation":"INSERT","table":"ai_score_write","rows":[{"user_id":1001,"score":"92.5","summary":"Example"}]}
```

Create that table upstream and authorize its real identity. Match actual column types. rows must be an array of objects, not a double-encoded JSON string. Use the platform variable picker and inspect the final request preview rather than copying another platform's template syntax.

Default gateway HTTP async budget is50 seconds; allow at least60 seconds on the client and typically120 seconds on the reverse proxy. Client timeout does not increase the gateway budget. Check HTTP status and the documented business code, and preserve traceId/requestId on failures.

Inside a platform container, localhost means that container. Docker Desktop can use a reachable host endpoint such as host.docker.internal; Linux may require host-gateway or a service name on a shared Docker network. A gateway bound only to host loopback is not directly reachable through the host network interface: use the reverse proxy or an explicitly controlled network/listener.

Do not automatically replay writes: a timeout may occur after commit and requestId does not deduplicate. Respect Retry-After on429 and apply a business-safe retry policy.

## Legacy demo

POST /api/insert uses a separate legacy X-API-Key, not a new machine token. Body:
```json
{"table":"ai_score_write","insert_data":[{"user_id":1001,"score":92.5,"summary":"Example"}]}
```
Success code is numeric0. New integrations should use the versioned data API. Migration changes headers, body fields and response checks together.

## Operations

V1 is single-instance. Default execution limits are10 global and5 per source, per instance. Database transactions, constraints and conditional updates provide concurrency correctness; no JVM table lock is applied. User removal means disable/revoke, not physical deletion. Registration is disabled by default. Back up metadata and uploaded drivers together, and preserve encryption keys separately. Invalid new passwords return400; passwords require at least8 characters and at most72 UTF-8 bytes.

## Business-user onboarding and batching

ADMIN creates a USER account, configures/tests the data source, and separately issues an INSERT-scoped JSON machine token for the exact table. USER membership does not own or automatically authorize the token: application/member authorization is outside V1. Deliver URL, token and field contract through a secure channel. The caller uses the machine token directly; an admin login JWT is not required.

See examples/batch_insert.py (Python standard library), examples/BatchInsert.java (JDK17 standard library), and examples/rows.jsonl. Set GATEWAY_URL to the service root, GATEWAY_TOKEN from a secret, and GATEWAY_TABLE to the existing target table. Run python examples/batch_insert.py examples/rows.jsonl or java examples/BatchInsert.java examples/rows.jsonl.

These examples send100 rows per request sequentially, stop on error, and never retry automatically. Reduce batch size for large rows. Each request is a separate transaction; earlier successful batches remain committed if a later batch fails. This is client-side batching, not a pagination endpoint or resumable import service. Require transactional writes for multirow INSERT. Record confirmed batches/business keys upstream; requestId is tracing only.

Success HTTP200 contains code="OK", message, traceId, requestId and data. INSERT data has operation, table, inputRows, affectedRows (nullable when unreliable), affectedRowsReliable and transactional. UPDATE/DELETE omit inputRows; zero affected rows may still succeed. SELECT has operation/table/rows/returnedRows/truncated.

Errors contain code/message/traceId and optional requestId/sqlState/vendorCode/details; absent values are omitted. Typical HTTP statuses:400 validation;401 authentication;403 authorization;409 constraint/deadlock/config conflict;413 body limit;415 media type;422 unsupported capability/transaction/batch;429 admission/queue rejection with Retry-After;503 unavailable/draining/uncertain commit;504 lock/execution timeout;500/502 internal/target failure. Never interpret timeout as proof of rollback. See the Chinese guide and OpenAPI for JSON examples and exact schemas.

## v1.1.0 Token list maintenance

The UI defaults to active tokens (enabled, unrevoked and unexpired); choose Revoked or All to inspect other states. The paginated API retains enabled/revoked parameters; the UI uses one state selector. Revoke first, then Delete; batch deletion accepts at most100 selected revoked tokens. The confirmation explains that call/audit history is retained. There is no automatic30-day cleanup, restore action or Keep button.

Deletion is a soft-delete marker in new schema V6 table api_token_archive. Original token records and historical references remain, including data-source deletion restrictions. Marker and success audit commit in one transaction; sorted row locks coordinate concurrent deletion. A missing or non-revoked item rolls back the entire batch. Deleted tokens disappear from lists and admin detail/update/rotate; revoked credentials remain unusable.

New ADMIN routes: POST /api/admin/tokens/{id}/delete and POST /api/admin/tokens/delete with {"ids":[1,2]}. Legacy DELETE /api/admin/tokens/{id} still revokes. The paginated endpoint accepts status=active/revoked/all; omitted status retains API compatibility while the UI defaults to active. Deleted entries stay hidden even under All.

Back up metadata/drivers before upgrade; Flyway applies V6 automatically. Preserve v1.0.0; do not run an older migration set against V6 without a verified rollback plan.
