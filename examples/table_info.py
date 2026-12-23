"""Python 3, no dependencies. Call the machine-token table-info endpoint."""
import json
import os
import sys
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def main():
    token = os.environ.get("GATEWAY_TOKEN")
    table = os.environ.get("GATEWAY_TABLE")
    if not token or not table:
        raise SystemExit("Set GATEWAY_TOKEN and GATEWAY_TABLE")
    payload = {"table": table}
    if os.environ.get("GATEWAY_CATALOG"):
        payload["catalog"] = os.environ["GATEWAY_CATALOG"]
    if os.environ.get("GATEWAY_SCHEMA"):
        payload["schema"] = os.environ["GATEWAY_SCHEMA"]
    if "--sample" in sys.argv[1:]:
        payload["includeSample"] = True
    request = Request(
        os.environ["GATEWAY_URL"].rstrip("/") + "/api/v1/table-info",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
        },
        method="POST",
    )
    try:
        with urlopen(request, timeout=65) as response:
            result = json.load(response)
    except HTTPError as error:
        # Read the safe error body; never print the token. Do not retry automatically.
        print("STOP", "HTTP", error.code, "Retry-After", error.headers.get("Retry-After"), file=sys.stderr)
        try:
            print(error.read().decode("utf-8"), file=sys.stderr)
        except Exception:
            pass
        raise SystemExit(1)
    except (OSError, TimeoutError):
        print("STOP: transport failure; reconcile before retry", file=sys.stderr)
        raise SystemExit(1)
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
