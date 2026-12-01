"""Replay allocation, rejection, cancellation and expiry against the local HTTP service."""
import argparse
import json
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def run(port):
    base = f"http://127.0.0.1:{port}"

    def call(method, path, expected, body=None):
        data = json.dumps(body).encode() if body is not None else None
        try:
            reply = urlopen(Request(base + path, data=data, method=method,
                            headers={"Content-Type":"application/json"}),timeout=5)
        except HTTPError as error:
            reply=error
        with reply:
            if reply.status != expected:
                raise RuntimeError(f"{method} {path}: {reply.status}, expected {expected}")
            return json.load(reply)

    def hold(order, qty, ttl=90, expected=201):
        return call("PUT",f"/holds/{order}",expected,{"sku":"DEMO-SKU","quantity":qty,"ttlSeconds":ttl})

    start = call("GET","/stock/DEMO-SKU",200)
    primary = hold("DEMO-A",6)
    split = hold("DEMO-B",6)
    hold("DEMO-C",1,expected=409)
    full = call("GET","/stock/DEMO-SKU",200)
    confirmed = call("POST","/holds/DEMO-A/confirm",200)
    cancelled = call("DELETE","/holds/DEMO-B",200)
    hold("DEMO-D",2,ttl=1)
    time.sleep(1.10)
    expired = call("GET","/holds/DEMO-D",200)
    end = call("GET","/stock/DEMO-SKU",200)
    return {"start":start,"primary":primary,"split":split,"rejected_http":409,"full":full,
            "confirmed":confirmed,"cancelled":cancelled,"expired":expired,"end":end}


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port",type=int,default=8080)
    print(json.dumps(run(parser.parse_args().port),ensure_ascii=False,indent=2))
