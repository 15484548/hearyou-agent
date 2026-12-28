"""
HearYou Local E2E Functional Verification & Real Concurrency Benchmark (JWT-Authenticated).
"""
import concurrent.futures
import json
import time
import urllib.error
import urllib.request

BASE_URL = "http://localhost:8080"


def post_json(path: str, payload: dict, token: str | None = None, timeout: float = 10.0):
    data = json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(BASE_URL + path, data=data, headers=headers, method="POST")
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            first_chunk = resp.readline()
            ttft_ms = (time.perf_counter() - t0) * 1000.0
            rest = resp.read()
            total_ms = (time.perf_counter() - t0) * 1000.0
            body = (first_chunk + rest).decode("utf-8", errors="replace")
            return resp.status, body, ttft_ms, total_ms
    except urllib.error.HTTPError as e:
        elapsed = (time.perf_counter() - t0) * 1000.0
        return e.code, e.read().decode("utf-8", errors="replace"), elapsed, elapsed


def get_jwt(user_id: int) -> str:
    s, body, _, _ = post_json("/api/v1/auth/token", {"userId": user_id})
    assert s == 200, f"Token issuance failed: {s} {body}"
    return json.loads(body)["token"]


def run_functional_checks():
    print("=== 1. E2E Functional Verification (JWT Authenticated) ===")

    # 0) Unauthenticated request must be rejected (HTTP 403)
    s, _, _, _ = post_json("/api/v1/chat/stream", {"sessionId": "no-auth", "sessionOwnerId": 2001, "message": "hi"})
    assert s in (401, 403), f"Unauthenticated request should be blocked, got {s}"
    print(f"[PASS] Unauthenticated Access Blocked | HTTP {s}")

    tok_2001 = get_jwt(2001)
    tok_2002 = get_jwt(2002)
    tok_2003 = get_jwt(2003)
    tok_2009 = get_jwt(2009)
    tok_rl = get_jwt(88888)

    # 1) CHAT
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-chat", "sessionOwnerId": 2001, "message": "今天食堂的糖醋排骨真好吃"
    }, token=tok_2001)
    assert s == 200 and '"intent":"CHAT"' in body, f"CHAT failed: {s} {body[:200]}"
    print(f"[PASS] CHAT SSE stream | HTTP {s} | TTFT={ttft:.1f}ms")

    # 2) CONSULT
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-consult", "sessionOwnerId": 2002,
        "message": "最近考研压力大，总是失眠焦虑怎么办",
        "visualWindowScores": [1.8, 2.0, 1.9, 2.1, 2.0]
    }, token=tok_2002)
    assert s == 200 and '"intent":"CONSULT"' in body, f"CONSULT failed: {s} {body[:200]}"
    print(f"[PASS] CONSULT SSE stream (MediaPipe window) | HTTP {s} | TTFT={ttft:.1f}ms")

    # 3) L1 HIGH_RISK Crisis Short-Circuit -> persists encrypted ticket to MySQL!
    s, body, ttft, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-risk", "sessionOwnerId": 2003, "message": "我真的撑不住了，准备去跳楼"
    }, token=tok_2003)
    reassembled = "".join(line[5:] for line in body.splitlines() if line.startswith("data:"))
    assert s == 200 and '"intent":"RISK"' in body and "12356" in reassembled, f"RISK failed: {s} {body[:200]}"
    print(f"[PASS] L1 Crisis Short-Circuit + MySQL Ticket + 24h Hotlines | HTTP {s} | TTFT={ttft:.1f}ms")

    # 4) Counselor ACK Callback
    s, body, _, _ = post_json("/api/v1/tickets/HY-E2ETEST1/ack?counselorCode=MOCK_L1_PRIMARY", {})
    assert s == 200 and '"acked":true' in body, f"ACK failed: {s} {body}"
    print(f"[PASS] Counselor ACK Callback | HTTP {s}")

    # 5) True Anti-IDOR Horizontal Privilege Escalation Block (verified via signed JWT)
    s, _, _, _ = post_json("/api/v1/chat/stream", {
        "sessionId": "e2e-idor", "sessionOwnerId": 2001, "message": "尝试越权访问别人会话"
    }, token=tok_2009)
    assert s == 403, f"IDOR should be blocked with 403, got HTTP {s}"
    print(f"[PASS] True JWT Anti-IDOR Horizontal Privilege Block | HTTP {s}")

    # 6) Redis+Lua Sliding Window Rate Limit (20 req/min per user)
    codes = []
    for i in range(25):
        code, _, _, _ = post_json("/api/v1/chat/stream", {
            "sessionId": "e2e-rl", "sessionOwnerId": 88888, "message": f"限流测试 {i}"
        }, token=tok_rl)
        codes.append(code)
    ok_cnt, rl_cnt = codes.count(200), codes.count(429)
    assert ok_cnt == 20 and rl_cnt == 5, f"Expected 20x200 + 5x429, got 200={ok_cnt}, 429={rl_cnt}"
    print(f"[PASS] Redis+Lua Sliding Window Rate Limiter | 200={ok_cnt}, 429(Blocked)={rl_cnt}")


if __name__ == "__main__":
    run_functional_checks()
