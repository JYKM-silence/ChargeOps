import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from rag_eval.evaluation import Case, compare
from rag_eval.runner import build_run, demo_pair, run_cases
from rag_eval.sources import ChargeOpsClient, SourceError
from rag_eval.storage import load_runs, save_run


class FixtureHandler(BaseHTTPRequestHandler):
    references = [{"source": "faq.md", "section": "分时规则", "score": 0.73, "snippet": "按时段分段计费"}]

    def log_message(self, *args):
        pass

    def finish_json(self, payload, status=200):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.headers.get("token") != "test-only":
            return self.finish_json({}, 401)
        url = urlsplit(self.path)
        if url.path != "/api/admin/ai-ops/knowledge/search":
            return self.finish_json({}, 404)
        question = parse_qs(url.query).get("query", [None])[0]
        if question == "充电怎么收费？":
            return self.finish_json({"code": 1, "data": self.references})
        if question == "模型未配置":
            return self.finish_json({"code": 0, "msg": "AI 助手未启用，请联系部署人员配置模型"})
        if question == "模型暂不可用":
            return self.finish_json({"code": 0, "msg": "AI 助手暂时不可用，请稍后重试或手工录入"})
        if question == "连接中断":
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", "100")
            self.end_headers()
            self.wfile.write(b'{"code":')
            return
        return self.finish_json({"code": 0, "msg": "fixture rejects unknown query"})

    def do_POST(self):
        assert self.path == "/api/admin/ai-ops/chat"
        assert self.headers.get("token") == "test-only"
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.chat_requests.append(body)
        self.finish_json({"code": 1, "data": {
            "sessionId": body["sessionId"], "retrievalQuery": "分时计费",
            "answer": "按时段分段计费。", "references": self.references,
        }})


class WorkbenchTests(unittest.TestCase):
    def setUp(self):
        self.http = ThreadingHTTPServer(("127.0.0.1", 0), FixtureHandler)
        self.http.chat_requests = []
        self.thread = threading.Thread(target=self.http.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        self.thread.start()
        self.url = f"http://127.0.0.1:{self.http.server_port}"
        self.cases = [
            Case("a", "充电怎么收费？", (("faq.md", "分时规则"),)),
            Case("b", "那第二点呢？", (("faq.md", "分时规则"),), history=("先说有哪些规则",)),
            Case("c", "接口拒绝的题", negative=True),
        ]

    def tearDown(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join()

    def test_search_excludes_followups_and_records_api_errors(self):
        client = ChargeOpsClient(self.url, "test-only")
        rows = run_cases(client, self.cases, "retrieval")
        self.assertEqual([row["status"] for row in rows], ["ok", "skipped", "error"])
        self.assertEqual(rows[0]["rank"], 1)
        self.assertIn("code=0", rows[2]["detail"])

    def test_live_followup_has_new_session_and_saved_warmup(self):
        rows = run_cases(ChargeOpsClient(self.url, "test-only"), self.cases[:2], "chat")
        first, warmup, followup = self.http.chat_requests
        self.assertEqual(warmup["question"], "先说有哪些规则")
        self.assertEqual(warmup["sessionId"], followup["sessionId"])
        self.assertNotEqual(first["sessionId"], followup["sessionId"])
        self.assertEqual(rows[1]["retrieval_query"], "分时计费")
        self.assertEqual(rows[1]["history_answers"], ["按时段分段计费。"])

    def test_authentication_failure_aborts_run(self):
        with self.assertRaisesRegex(SourceError, "401"):
            run_cases(ChargeOpsClient(self.url, "bad-token"), self.cases, "retrieval")

    def test_model_disabled_stops_run_with_configuration_hint(self):
        with self.assertRaisesRegex(SourceError, "未启用"):
            run_cases(ChargeOpsClient(self.url, "test-only"), [Case("disabled", "模型未配置", negative=True)], "retrieval")

    def test_model_unavailability_is_recorded_per_case(self):
        case = Case("offline", "模型暂不可用", negative=True)
        first, second = run_cases(ChargeOpsClient(self.url, "test-only"), [case, self.cases[0]], "retrieval")
        self.assertIn("暂时不可用", first["detail"])
        self.assertEqual(second["status"], "ok")

    def test_truncated_http_response_does_not_abort_the_batch(self):
        case = Case("interrupted", "连接中断", negative=True)
        first, second = run_cases(ChargeOpsClient(self.url, "test-only"), [case, self.cases[0]], "retrieval")
        self.assertEqual(first["status"], "error")
        self.assertEqual(second["status"], "ok")

    def test_database_reopens_and_compares_completed_runs(self):
        with tempfile.TemporaryDirectory() as directory:
            database = Path(directory) / "runs.sqlite3"
            self.assertEqual(load_runs(database), [])
            rows = run_cases(ChargeOpsClient(self.url, "test-only"), self.cases, "retrieval")
            first = build_run("A", "live", "retrieval", {"top_k": 2}, self.cases, rows)
            second = build_run("B", "live", "retrieval", {"top_k": 2}, self.cases, rows)
            save_run(database, first)
            save_run(database, second)
            after, before = load_runs(database)
            self.assertEqual(before["summary"]["error"], 1)
            self.assertEqual(compare(before, after)[0]["change"], "unchanged")

    def test_demo_is_explicit_and_has_both_comparison_directions(self):
        before, after = demo_pair()
        self.assertEqual(before["source"], "demo")
        self.assertEqual({row["change"] for row in compare(before, after)}, {"regression", "improvement", "unchanged"})

    def test_demo_cli_output_is_utf8_under_a_legacy_windows_code_page(self):
        with tempfile.TemporaryDirectory() as directory:
            database = Path(directory) / "runs.sqlite3"
            result = subprocess.run(
                [sys.executable, "-m", "rag_eval", "--db", str(database), "demo"],
                cwd=Path(__file__).resolve().parents[1],
                env={**os.environ, "PYTHONIOENCODING": "cp936"}, capture_output=True, check=True,
            )
            payload = [json.loads(line) for line in result.stdout.decode("utf-8").splitlines()]
            self.assertIn("演示 A", payload[0]["label"])
            self.assertEqual(len(load_runs(database)), 2)
