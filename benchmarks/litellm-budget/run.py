#!/usr/bin/env python3
"""LiteLLM 가상 키 예산(max_budget)이 동시 요청에서 얼마나 초과되는지 잰다.

키를 새로 만들고, 워커 W개가 거절당할 때까지 요청을 계속 보낸다.
성공한 응답의 usage로 실제 비용을 클라이언트 쪽에서 직접 계산해서 예산과 비교한다.
LiteLLM이 기록한 지출(spend)도 함께 읽어서 기록 누락이 있는지 본다.
표준 라이브러리만 쓴다.
"""
import argparse
import json
import threading
import time
import urllib.error
import urllib.request

PRICE_IN = 0.00001   # config.yaml의 input_cost_per_token과 같아야 한다
PRICE_OUT = 0.0001   # config.yaml의 output_cost_per_token과 같아야 한다
MASTER = "sk-local-test-master"


def request(method, url, key, body=None, timeout=900):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(
        url, data=data, method=method,
        headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, raw.decode(errors="replace")
    except Exception as e:  # 타임아웃, 연결 오류
        return -1, repr(e)


def make_key(base, budget):
    status, body = request("POST", f"{base}/key/generate", MASTER, {"max_budget": budget})
    if status != 200:
        raise SystemExit(f"key/generate failed: {status} {body}")
    return body["key"]


def key_spend(base, key):
    status, body = request("GET", f"{base}/key/info?key={key}", MASTER)
    return body["info"]["spend"] if status == 200 else None


def call(base, key, max_tokens):
    t0 = time.monotonic()
    status, body = request("POST", f"{base}/v1/chat/completions", key, {
        "model": "local",
        "max_tokens": max_tokens,
        "messages": [{"role": "user", "content": "Count from 1 to 500."}],
    })
    lat = time.monotonic() - t0
    if status == 200:
        u = body["usage"]
        cost = u["prompt_tokens"] * PRICE_IN + u["completion_tokens"] * PRICE_OUT
        return {"ok": True, "cost": cost, "lat": lat, "end": time.monotonic()}
    return {"ok": False, "status": status, "err": str(body)[:300], "lat": lat}


def run(bases, workers, budget, max_tokens, flush_wait, label):
    key = make_key(bases[0], budget)
    results, lock = [], threading.Lock()
    start = threading.Barrier(workers)
    cap = int(budget / (max_tokens * PRICE_OUT) * 4) + workers * 4  # 무한 루프 방지

    def worker(i):
        base = bases[i % len(bases)]
        start.wait()
        while True:
            with lock:
                if len(results) >= cap:
                    return
            r = call(base, key, max_tokens)
            r["node"] = base
            with lock:
                results.append(r)
            if not r["ok"]:
                return

    t0 = time.monotonic()
    threads = [threading.Thread(target=worker, args=(i,)) for i in range(workers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    elapsed = time.monotonic() - t0

    ok = [r for r in results if r["ok"]]
    bad = [r for r in results if not r["ok"]]
    budget_rejects = [r for r in bad if "budget" in r["err"].lower()]
    other_errors = [r for r in bad if r not in budget_rejects]
    cost = sum(r["cost"] for r in ok)
    per_req = cost / len(ok) if ok else 0
    time.sleep(flush_wait)  # LiteLLM이 지출을 DB에 쓸 시간을 준다
    recorded = key_spend(bases[0], key)

    summary = {
        "label": label,
        "nodes": len(bases),
        "workers": workers,
        "max_tokens": max_tokens,
        "budget": budget,
        "ok_requests": len(ok),
        "requests_within_budget": int(budget // per_req) + 1 if per_req else None,
        "actual_cost": round(cost, 6),
        "overshoot_usd": round(cost - budget, 6),
        "overshoot_pct": round((cost - budget) / budget * 100, 1),
        "litellm_recorded_spend": recorded,
        "recorded_minus_actual": round(recorded - cost, 6) if recorded is not None else None,
        "budget_rejects": len(budget_rejects),
        "other_errors": len(other_errors),
        "elapsed_s": round(elapsed, 1),
        "p50_latency_s": round(sorted(r["lat"] for r in ok)[len(ok) // 2], 2) if ok else None,
        "reject_sample": budget_rejects[0]["err"][:160] if budget_rejects else None,
        "error_sample": other_errors[0]["err"][:160] if other_errors else None,
    }
    print(json.dumps(summary, ensure_ascii=False), flush=True)
    return summary


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--bases", default="http://localhost:4000", help="쉼표로 구분한 LiteLLM 주소. 워커가 돌아가며 쓴다")
    p.add_argument("--workers", type=int, nargs="+", default=[1])
    p.add_argument("--budget", type=float, default=0.05)
    p.add_argument("--max-tokens", type=int, default=64)
    p.add_argument("--flush-wait", type=float, default=15)
    p.add_argument("--label", default="")
    a = p.parse_args()
    for w in a.workers:
        run(a.bases.split(","), w, a.budget, a.max_tokens, a.flush_wait, a.label)
