# V1.2 User Guide (development; runtime version remains 1.1.0)

## Setup

Use JDK17. Build the frontend with pnpm install --frozen-lockfile and pnpm run build, then package the backend using mvnw.cmd -DskipTests package (Linux: ./mvnw). Run the resulting JAR. Keep the working directory and APP_STORAGE_ROOT stable: relative H2 paths otherwise point to a different development database.

Open http://127.0.0.1:3316/. Fresh databases initialize admin/admin and require a password change; existing credentials are preserved. Production requires a dedicated MySQL metadata database, persistent driver storage, independent APP_CRYPTO_KEY and APP_JWT_SECRET, and HTTPS. Follow DEPLOYMENT.md.

### V1.2 authorization workflow (ADMIN → USER → application)

1. ADMIN signs in, configures a data source's CRUD operations and independent **View table structure** capability. They are separate; SELECT does not imply table-info and table-info does not imply SELECT. At least one capability must remain.
2. ADMIN creates a USER under **Users & authorization → User management**, then grants that USER an enabled data source, exact physical tables (catalog/schema/table, never merging same-name tables in different schemas), only the data source's current CRUD operations and optional table-info under **Users & authorization → User grants**. Table-info-only grants and pre-configuration for a disabled USER are allowed; a disabled USER's effective permissions are empty.
3. USER's first login forces a password change. USER sees only **My data sources** and **My tokens**; direct ADMIN URLs are rejected by the route guard. ADMIN pages do not call USER-only `/api/me/**` endpoints.
4. **My data sources** is a safe projection: data source name, authorized tables, effective CRUD and table-info. It never returns JDBC URL, database username/password, driver path or pool settings. Without table-info the table/column browser is closed, but the USER can still create a CRUD token for authorized tables.
5. Under **My tokens**, USER creates, edits, rotates, revokes, deletes or batch-deletes (up to 100) only their own tokens. Creation selects only a currently authorized data source, a subset of grant tables, effective operations, table-info and optional expiry; the plugin is fixed to `json`; owner, grant and grantVersion are server-decided. Table-info-only tokens are allowed, but at least one table and one capability are required. Plaintext is shown once in the create/rotate result and cleared on close, navigation or account switch; it is never stored in localStorage/sessionStorage, URLs or lists.
6. Editing/revoking a grant or disabling USER revokes associated USER tokens in the same transaction; the response/page shows the server `userTokensRevoked` count. Reauthorization never revives old tokens. Pausing a data source is temporary and does not revoke tokens; after restore, permissions are intersected again. A USER who lost authorization can still revoke/delete their own old tokens; another owner's token ID and unknown IDs return a safe 404.
7. ADMIN **Access tokens** keeps the original management surface, shows ADMIN/USER ownership and supports `ownerType`/`ownerUserId` filters. When managing a USER token, owner, grant and data source are read-only. ADMIN-created tokens remain ADMIN-owned. Legacy API keys keep the `/api/insert` compatibility and cannot call table-info.

### V1.2 table-info endpoint `POST /api/v1/table-info`

A machine token calls this separate endpoint with `Authorization: Bearer igt_...` and `Content-Type: application/json`. It does not use the `/api/v1/data` CRUD operation field and rejects admin JWTs and legacy X-API-Key headers.

Without sample:
```json
{"table":"demo_records"}
```
With sample:
```json
{"requestId":"ti-1","table":"demo_records","includeSample":true}
```
- `includeSample` defaults to false when omitted; explicit null, string or any wrong type is rejected. Unknown fields, duplicate keys, trailing tokens, invalid UTF-8 and wrong Content-Type are also rejected.
- Sample requires current effective SELECT; without it the whole request is rejected with 403 before target data access, never a partial structure-only success.
- A sample is at most 10 rows, with an 11th-row probe for `truncated`. Missing and unauthorized tables use the same safe message.
- The response contains the real table identity, columns with `primaryKey` flags, `primaryKeys` sorted by JDBC KEY_SEQ, reference DDL, `ddlSource` (DATABASE/JDBC_METADATA/NONE), `ddlExact`, `includeSample`, sample and display-only `effectivePermissions` for this call.
- Reference DDL is read-only and never executed. MySQL-compatible dialects use `SHOW CREATE TABLE` for the resolved qualified table; other dialects fall back to bounded JDBC metadata DDL. Timeouts/cancellation/connection/permission/target errors are returned as data-plane errors, not successful fallbacks. `ddlExact=true` does not guarantee recreating every index, trigger or partition.
- The complete response is bounded by `data.select.max-response-bytes`. `data_call_log` records `TABLE_INFO`, table, status, sample row count, timing and a redacted error; it never stores DDL, columns, sample values, tokens or connection information. TABLE_INFO writes no management audit and does not update `last_used_at`.

Successful response (without sample, illustrative):
```json
{"code":"OK","message":"ok","traceId":"trace-example","requestId":null,"data":{"operation":"TABLE_INFO","table":{"catalog":null,"schema":"PUBLIC","table":"demo_records"},"columns":[{"columnName":"ID","typeName":"BIGINT","sqlType":-5,"columnSize":19,"decimalDigits":0,"nullable":false,"defaultValue":null,"autoIncrement":true,"generated":false,"ordinalPosition":1,"primaryKey":true}],"primaryKeys":["ID"],"ddl":"CREATE TABLE ...","ddlSource":"JDBC_METADATA","ddlExact":false,"includeSample":false,"sample":null,"effectivePermissions":{"allowedOperations":["SELECT"],"allowTableInfo":true,"allowedTables":[...]}}}
```
Errors use `code/message/traceId/requestId/...`: 401 authentication; 403 table/sample permission (same safe message for missing/unauthorized); 409 grant/token state changed; 422 response limit/unsupported type/feature; 429 admission; 503 unavailable; 502/504 target errors, as documented in OpenAPI. Sensitive SQL/credentials are never returned.

Python/Java minimal table-info examples (token from environment, no automatic retry):
```sh
python examples/table_info.py
python examples/table_info.py --sample
java examples/TableInfo.java
java examples/TableInfo.java --sample
```
Set `GATEWAY_URL`, `GATEWAY_TOKEN`, `GATEWAY_TABLE`; optional `GATEWAY_CATALOG`/`GATEWAY_SCHEMA`. Batch CRUD examples are `examples/batch_insert.py` and `examples/BatchInsert.java`.

## Admin workflow

Select a built-in JDBC driver or upload a trusted vendor JAR. Configure a target data source, save, explicitly test the connection and inspect live table/column metadata. Configure the data source CRUD ceiling and independent table-info; shrinking them affects existing credentials' effective permissions. Create/disable USER accounts and use **User grants** for tables and capabilities; see the V1.2 workflow above. A new ADMIN token is still ADMIN-owned; USER tokens are created by USER under **My tokens**. Store the one-time plaintext in the caller's secret store, never in Git, URLs or logs.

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

ADMIN creates a USER account and configures the data source CRUD/table-info ceilings, then grants that USER exact tables, CRUD operations and table-info under **Users & authorization → User grants**. The grant is the authorization source for USER-owned tokens; the USER logs in (first login changes password) and creates a scoped token under **My tokens**. A grant edit/revoke or user disable is destructive to associated USER tokens; reauthorization does not restore old tokens. Deliver the URL, field contract and the one-time token through a secure channel. The caller uses the machine token directly; an admin login JWT is not required.

See examples/batch_insert.py (Python standard library), examples/BatchInsert.java (JDK17 standard library), and examples/rows.jsonl. Set GATEWAY_URL to the service root, GATEWAY_TOKEN from a secret, and GATEWAY_TABLE to the existing target table. Run python examples/batch_insert.py examples/rows.jsonl or java examples/BatchInsert.java examples/rows.jsonl. Table-info examples are examples/table_info.py and examples/TableInfo.java.

These examples send100 rows per request sequentially, stop on error, and never retry automatically. Reduce batch size for large rows. Each request is a separate transaction; earlier successful batches remain committed if a later batch fails. This is client-side batching, not a pagination endpoint or resumable import service. Require transactional writes for multirow INSERT. Record confirmed batches/business keys upstream; requestId is tracing only.

Success HTTP200 contains code="OK", message, traceId, requestId and data. INSERT data has operation, table, inputRows, affectedRows (nullable when unreliable), affectedRowsReliable and transactional. UPDATE/DELETE omit inputRows; zero affected rows may still succeed. SELECT has operation/table/rows/returnedRows/truncated.

Errors contain code/message/traceId and optional requestId/sqlState/vendorCode/details; absent values are omitted. Typical HTTP statuses:400 validation;401 authentication;403 authorization;409 constraint/deadlock/config conflict;413 body limit;415 media type;422 unsupported capability/transaction/batch;429 admission/queue rejection with Retry-After;503 unavailable/draining/uncertain commit;504 lock/execution timeout;500/502 internal/target failure. Never interpret timeout as proof of rollback. See the Chinese guide and OpenAPI for JSON examples and exact schemas.

## v1.2 USER token list (supplement)

USER's **My tokens** defaults to active tokens and can switch to revoked/all. Creation only selects a currently authorized data source, a subset of grant tables, effective operations, table-info and expiry; the plugin is fixed to `json`. Edit/rotate/revoke/single/batch delete (up to 100) are non-reviving. After losing authorization or pausing a data source, USER can still revoke/delete old tokens. ADMIN **Access tokens** keeps its original list and shows ownership with ownerType/ownerUserId filters; USER token owner/grant/data source are read-only. Legacy API keys remain `/api/insert`-only and cannot use table-info. `userTokensRevoked` is the server count in grant update/revoke responses and is displayed by the UI.

## v1.1.0 Token list maintenance

The UI defaults to active tokens (enabled, unrevoked and unexpired); choose Revoked or All to inspect other states. The paginated API retains enabled/revoked parameters; the UI uses one state selector. Revoke first, then Delete; batch deletion accepts at most100 selected revoked tokens. The confirmation explains that call/audit history is retained. There is no automatic30-day cleanup, restore action or Keep button.

Deletion is a soft-delete marker in new schema V6 table api_token_archive. Original token records and historical references remain, including data-source deletion restrictions. Marker and success audit commit in one transaction; sorted row locks coordinate concurrent deletion. A missing or non-revoked item rolls back the entire batch. Deleted tokens disappear from lists and admin detail/update/rotate; revoked credentials remain unusable.

New ADMIN routes: POST /api/admin/tokens/{id}/delete and POST /api/admin/tokens/delete with {"ids":[1,2]}. Legacy DELETE /api/admin/tokens/{id} still revokes. The paginated endpoint accepts status=active/revoked/all; omitted status retains API compatibility while the UI defaults to active. Deleted entries stay hidden even under All.

Back up metadata/drivers before upgrade; Flyway applies V6 automatically. Preserve v1.0.0; do not run an older migration set against V6 without a verified rollback plan.
