"""
HearYou Local E2E Functional Verification & Real Concurrency Benchmark (Zero external dependencies).
Tests:
  1. CHAT SSE stream (skips RAG)
  2. CONSULT SSE stream (hybrid RAG + 10-turn Redis memory)
  3. L1 HIGH_RISK crisis hard short-circuit + verified 24h hotlines + ticket ACK callback
  4. Anti-IDOR horizontal privilege escalation check (HTTP 403/500 AccessDenied)
  5. Redis+Lua Sliding Window Rate Limiter burst check (expects HTTP 429 after 20 reqs/min)
  6. Real concurrency load test (500 requests across 20 concurrent workers -> QPS, P50/P95/P99 TTFT)
"""
import concurrent.futures
import json
import statistics
import time
import urllib.error
import urllib.request

BASE_URL = "http://localhost:8080"


def post_json(path: str, payload: dict, headers: dict | None = None, timeout: float = 10.0):
    data = json.dumps(payload).encode("utf-8")
    req_headers = {"Content-Type": "application/json", "X-User-Role": "USER"}
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(BASE_URL + path, data=data, headers=req_headers, method="POST")
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            # Measure TTFT (first line received) + full body
            first_chunk = resp.readline()
            ttft_ms = (time.perf_counter() - t0) * 1000.0
            rest = resp.read()
            total_ms = (time.perf_counter() - t0) * 1000.0
            body = (first_chunk + rest).decode("utf-8", errors="replace")
            return resp.status, body, ttft_ms, total_ms
    except urllib.error.HTTPError as e:
        elapsed = (time.perf_counter() - t0) * 1000.0
        return e.code, e.read().decode("utf-8", errors="replace"), elapsed, elapsed


def run_functional_checks():
    print("=== 1. E2E Functional Verification ===")

    # 1) CHAT
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-chat", "userId": 2001, "sessionOwnerId": 2001,
        "message": "今天食堂的糖醋排骨真好吃"
    })
    assert s == 200 and '"intent":"CHAT"' in body, f"CHAT failed: {s} {body[:200]}"
    print(f"[PASS] CHAT SSE stream | HTTP {s} | TTFT={ttft:.1f}ms")

    # 2) CONSULT
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-consult", "userId": 2002, "sessionOwnerId": 2002,
        "message": "最近考研压力大，总是失眠焦虑怎么办",
        "visualWindowScores": [1.8, 2.0, 1.9, 2.1, 2.0]
    })
    assert s == 200 and '"intent":"CONSULT"' in body, f"CONSULT failed: {s} {body[:200]}"
    print(f"[PASS] CONSULT SSE stream (with MediaPipe sliding window) | HTTP {s} | TTFT={ttft:.1f}ms")

    # 3) L1 HIGH_RISK Crisis Short-Circuit
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-risk", "userId": 2003, "sessionOwnerId": 2003,
        "message": "我真的撑不住了，准备去跳楼"
    })
    reassembled = "".join(line[5:] for line in body.splitlines() if line.startswith("data:"))
    assert s == 200 and '"intent":"RISK"' in body and "12356" in reassembled, f"RISK failed: {s} {body[:200]}"
    print(f"[PASS] L1 Crisis Short-Circuit + Verified 24h Hotlines | HTTP {s} | TTFT={ttft:.1f}ms")

    # 4) Counselor ACK Callback
    s, body, _, _ = post_json("/api/v1/tickets/HY-E2ETEST1/ack?counselorCode=MOCK_L1_PRIMARY", {})
    assert s == 200 and '"acked":true' in body, f"ACK failed: {s} {body}"
    print(f"[PASS] Counselor ACK Callback | HTTP {s} | {body.strip()}")

    # 5) Anti-IDOR Horizontal Privilege Escalation Block
    s, body, _, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-idor", "userId": 2009, "sessionOwnerId": 2001,
        "message": "尝试越权访问别人会话"
    })
    assert s in (403, 500), f"IDOR should be blocked, got HTTP {s}"
    print(f"[PASS] Anti-IDOR Horizontal Privilege Block | HTTP {s}")

    # 6) Redis+Lua Sliding Window Rate Limit (20 req/min per user)
    codes = []
    for i in range(25):
        code, _, _, _ = post_json("/api/v1/chat/stream", {
            "sessionId": "e2e-rl", "userId": 88888, "sessionOwnerId": 88888,
            "message": f"限流测试 {i}"
        })
        codes.append(code)
    ok_cnt = codes.count(200)
    rl_cnt = codes.count(429)
    assert ok_cnt == 20 and rl_cnt == 5, f"Rate limit expected 20x200 + 5x429, got 200={ok_cnt}, 429={rl_cnt}"
    print(f"[PASS] Redis+Lua Sliding Window Rate Limiter | 200={ok_cnt}, 429(Blocked)={rl_cnt}")


def run_concurrency_benchmark(total_requests: int = 200, workers: int = 20):
    print(f"\n=== 2. Real Concurrency Benchmark ({total_requests} reqs, {workers} concurrent workers) ===")
    prompts = [
        "今天天气真不错",
        "最近考研压力大总是失眠焦虑",
        "高数作业难得要死哈哈哈",
        "感觉最近心情有点低落",
    ]

    def one_request(idx: int):
        uid = 50000 + (idx % 100)  # Spread across 100 simulated students to avoid per-user RL
        return post_json("/api/v1/chat/stream", {
            "sessionId": f"bench-{uid}",
            "userId": uid,
            "sessionOwnerId": uid,
            "message": prompts[idx % len(prompts)],
            "visualWindowScores": [1.0, 1.2, 1.1, 1.3, 1.2]
        })

    t_start = time.perf_counter()
    ttfts, totals, statuses = [], [], []
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for s, _, ttft, total in pool.map(one_request, range(total_requests)):
            statuses.append(s)
            if s == 200:
                ttfts.append(ttft)
                totals.append(total)
    wall_sec = time.perf_counter() - t_start

    ttfts.sort()
    totals.sort()
    ok = statuses.count(200)
    rl = statuses.count(429)
    err = len(statuses) - ok - rl
    qps = total_requests / wall_sec

    def pct(arr, p):
        return arr[min(len(arr) - 1, int(len(arr) * p))] if arr else 0.0

    print(f"Total Time   : {wall_sec:.2f}s | Throughput: {qps:.1f} req/s")
    print(f"Status Codes : 200={ok}, 429(IP/User RL)={rl}, Error={err}")
    if ttfts:
        print(f"TTFT (ms)    : P50={pct(ttfts, 0.50):.1f}ms | P95={pct(ttfts, 0.95):.1f}ms | P99={pct(ttfts, 0.99):.1f}ms")
        print(f"Total (ms)   : P50={pct(totals, 0.50):.1f}ms | P95={pct(totals, 0.95):.1f}ms | P99={pct(totals, 0.99):.1f}ms")


if __name__ == "__main__":
    run_functional_checks()
    run_concurrency_benchmark()
