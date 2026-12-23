"""Python 3, no dependencies. Read one JSON object per JSONL line; sequential batches."""
import json, os, sys, uuid
from urllib.request import Request, urlopen
from urllib.error import HTTPError

def write_batch(rows):
    request_id = str(uuid.uuid4())
    payload = {"requestId": request_id, "operation": "INSERT", "table": os.environ["GATEWAY_TABLE"], "rows": rows}
    req = Request(os.environ["GATEWAY_URL"].rstrip("/") + "/api/v1/data",
                  data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                  headers={"Authorization": "Bearer " + os.environ["GATEWAY_TOKEN"], "Content-Type": "application/json"}, method="POST")
    try:
        with urlopen(req, timeout=65) as response:
            result = json.load(response)
    except HTTPError as error:
        # No retry: a write may have committed. Do not print headers or token.
        print("STOP", "HTTP", error.code, "requestId", request_id,
              "Retry-After", error.headers.get("Retry-After"), file=sys.stderr)
        raise SystemExit(1)
    except (OSError, TimeoutError):
        print("STOP: transport failure; reconcile before retry, requestId", request_id, file=sys.stderr)
        raise SystemExit(1)
    if result.get("code") != "OK":
        print("STOP", result.get("code"), "requestId", request_id, file=sys.stderr)
        raise SystemExit(1)
    print("OK", "requestId", request_id, "traceId", result.get("traceId"), "data", result.get("data"))

if __name__ == "__main__":
    batch = []
    with open(sys.argv[1], encoding="utf-8") as source:
        for line in source:
            if not line.strip():
                continue
            row = json.loads(line)
            if not isinstance(row, dict):
                raise ValueError("Each JSONL line must be an object")
            batch.append(row)
            if len(batch) == 100:
                write_batch(batch)
                batch = []
    if batch:
        write_batch(batch)
