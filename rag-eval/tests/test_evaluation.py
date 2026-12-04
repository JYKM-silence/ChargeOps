import json
import tempfile
import unittest
from pathlib import Path

from rag_eval.evaluation import Case, compare, evaluate, load_cases, paired_summaries, summarize


class EvaluationTests(unittest.TestCase):
    def test_native_fixture_loads_followup_and_alternatives(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cases.json"
            path.write_text(json.dumps({"version": 1, "cases": [{
                "id": "q", "question": "多久？",
                "expect": [{"source": "a.md", "section": "A"}, {"source": "b.md", "section": "B"}],
                "context": [{"role": "user", "text": "工单怎么处理？"}, {"role": "assistant", "text": "请看流程。"}],
            }]}), encoding="utf-8")
            case, = load_cases(path)
        self.assertEqual(case.group, "followup")
        self.assertEqual(case.history, ("工单怎么处理？",))
        self.assertEqual(case.expected, (("a.md", "A"), ("b.md", "B")))

    def test_duplicate_ids_are_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cases.json"
            row = {"id": "q", "question": "？", "negative": True}
            path.write_text(json.dumps({"version": 1, "cases": [row, row]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "重复"):
                load_cases(path)

    def test_an_answer_rule_must_list_alternatives_explicitly(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cases.json"
            row = {"id": "q", "question": "？", "expect": [{"source": "a.md", "section": "A"}],
                   "answer_groups": ["分段计费"]}
            path.write_text(json.dumps({"version": 1, "cases": [row]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "数组"):
                load_cases(path)

    def test_metrics_separate_negative_and_failed_requests(self):
        case = Case("q", "收费？", (("a.md", "费用"), ("b.md", "计费")))
        ranking = [{"source": "x.md", "section": "背景"}, {"source": "b.md", "section": "计费"}]
        negative = Case("n", "保修多久？", negative=True)
        results = [
            evaluate(case, ranking),
            evaluate(Case("miss", "怎么算？", case.expected), []),
            evaluate(negative, [ranking[0]]),
            evaluate(Case("err", "失败？", case.expected), status="error", detail="timeout"),
        ]
        summary = summarize(results)
        self.assertEqual(results[0]["rank"], 2)
        self.assertEqual(summary["hit_at_k"], 0.5)
        self.assertEqual(summary["mrr_at_k"], 0.25)
        self.assertEqual(summary["false_recall_rate"], 1.0)
        self.assertEqual(summary["error"], 1)

    def test_answer_groups_use_alternatives_and_exclude_unscored(self):
        case = Case("q", "收费？", (("a.md", "费用"),), answer_groups=(("分时", "分段"), ("单价",)))
        scored = evaluate(case, [], answer="按照分段规则计费。")
        unscored = evaluate(Case("other", "收费？", case.expected), [], answer="按时段")
        refused = evaluate(Case("n", "工作日？", negative=True, abstention=("资料未说明",)), [], answer="资料未说明。")
        self.assertEqual(scored["missing"], ["单价"])
        self.assertFalse(scored["answer_pass"])
        self.assertIsNone(unscored["answer_pass"])
        self.assertTrue(refused["answer_pass"])
        self.assertEqual(summarize([scored, unscored, refused])["answer_pass_rate"], 0.5)

    def test_compare_flags_regression_and_rejects_mismatched_dataset(self):
        case = Case("q", "收费？", (("a.md", "费用"),))
        before = {"dataset": "sha-a", "mode": "retrieval", "source": "demo",
                  "rows": [evaluate(case, [{"source": "a.md", "section": "费用"}])]}
        after = {**before, "rows": [evaluate(case, [])]}
        self.assertEqual(compare(before, after)[0]["change"], "regression")
        with self.assertRaisesRegex(ValueError, "题集"):
            compare(before, {**after, "dataset": "sha-b"})

    def test_comparison_metrics_share_successful_case_ids(self):
        common = Case("common", "怎么收费？", (("a.md", "分段"),))
        failed = Case("failed", "怎么支付？", (("a.md", "支付"),))
        a = {"dataset": "sha-a", "mode": "retrieval", "source": "live",
             "rows": [evaluate(common), evaluate(failed, [{"source": "a.md", "section": "支付"}])]}
        b = {**a, "rows": [evaluate(common), evaluate(failed, status="error", detail="超时")]}
        left, right = paired_summaries(compare(a, b))
        self.assertEqual((left["positive"], right["positive"]), (1, 1))
        self.assertEqual((left["hit_at_k"], right["hit_at_k"]), (0.0, 0.0))
