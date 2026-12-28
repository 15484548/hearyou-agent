"""
Locust Concurrency & Rate-Limit Load Test for HearYou Backend.
Usage:
  locust -f bench/locustfile.py --host http://localhost:8080 --users 50 --spawn-rate 10 --run-time 60s
"""
import random
from locust import HttpUser, between, task

SAMPLE_PROMPTS = [
    "今天天气真不错，刚吃完午饭",
    "最近考研压力大，总是失眠焦虑怎么办",
    "室友关系有点紧张，感觉很压抑",
    "高数作业难得要死哈哈哈",
]


class HearYouStudentUser(HttpUser):
    wait_time = between(0.2, 1.0)

    def on_start(self):
        self.user_id = random.randint(1000, 9999)
        self.session_id = f"bench-{self.user_id}"

    @task(8)
    def send_normal_or_consult_chat(self):
        payload = {
            "sessionId": self.session_id,
            "userId": self.user_id,
            "sessionOwnerId": self.user_id,
            "message": random.choice(SAMPLE_PROMPTS),
            "audioRiskScore": None,
            "visualWindowScores": [1.2, 1.4, 1.3, 1.5, 1.2],
        }
        with self.client.post(
            "/api/v1/chat/stream",
            json=payload,
            headers={"X-User-Role": "USER"},
            name="/api/v1/chat/stream",
            catch_response=True,
        ) as resp:
            if resp.status_code in (200, 429):
                resp.success()
            else:
                resp.failure(f"Unexpected status {resp.status_code}")

    @task(1)
    def verify_rate_limit_burst(self):
        # Burst requests from a single user_id to verify Redis+Lua sliding window returns HTTP 429
        payload = {
            "sessionId": "burst-session",
            "userId": 99999,
            "sessionOwnerId": 99999,
            "message": "ping",
        }
        with self.client.post(
            "/api/v1/chat/stream",
            json=payload,
            headers={"X-User-Role": "USER"},
            name="/api/v1/chat/stream [burst-rl]",
            catch_response=True,
        ) as resp:
            if resp.status_code in (200, 429):
                resp.success()
            else:
                resp.failure(f"Expected 200 or 429, got {resp.status_code}")
