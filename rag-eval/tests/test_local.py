import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from rag_eval.evaluation import Case
from rag_eval.local import BM25, Chunk, DEFAULT_KNOWLEDGE, load_corpus, run_local
from rag_eval.storage import load_runs


class LocalRetrievalTests(unittest.TestCase):
    def make_corpus(self, directory):
        root = Path(directory)
        (root / "faq.md").write_text(
            "# FAQ\n整站概览\n## 工单闭环\n通信中断要求七十二小时闭环。\n"
            "### 补充\n记录工单日志。\n## 计费说明\n按时段分段计费。\n", encoding="utf-8",
        )
        (root / "codes.md").write_text(
            "# 故障表\n## E-021 通信中断\n确认网络和终端状态。\n"
            "## E-073 功率模块过热\n记录温度告警。\n", encoding="utf-8",
        )
        return load_corpus(root)

    def test_split_preserves_source_section_and_subheading_text(self):
        with tempfile.TemporaryDirectory() as directory:
            corpus = self.make_corpus(directory)
            work_order = next(chunk for chunk in corpus.chunks if chunk.section == "工单闭环")
            self.assertEqual(len(corpus.chunks), 4)
            self.assertEqual(work_order.source, "faq.md")
            self.assertIn("### 补充", work_order.body)
            self.assertNotIn("整站概览", work_order.body)
            before = corpus.digest
            (Path(directory) / "codes.md").write_text("## 替换章节\n不同内容", encoding="utf-8")
            self.assertNotEqual(load_corpus(Path(directory)).digest, before)

    def test_ranking_matches_fault_code_and_respects_score_cutoff(self):
        with tempfile.TemporaryDirectory() as directory:
            index = BM25(self.make_corpus(directory).chunks)
        reference, = index.search("e-021", top_k=1)
        self.assertEqual((reference["source"], reference["section"]), ("codes.md", "E-021 通信中断"))
        self.assertGreater(reference["score"], 0)
        self.assertEqual(index.search("场外股指期权", top_k=4), [])
        self.assertEqual(index.search("e-021", top_k=1, min_score=reference["score"] + 0.01), [])

    def test_only_followups_use_the_history_strategy(self):
        cases = [
            Case("f", "多久？", (("faq.md", "工单闭环"),), history=("通信中断工单什么时候闭环？",)),
            Case("n", "保修多久？", negative=True),
        ]
        with tempfile.TemporaryDirectory() as directory:
            corpus = self.make_corpus(directory)
            before = run_local(cases, corpus, "A", top_k=4)
            after = run_local(cases, corpus, "B", top_k=4, context="last-user")
        self.assertEqual(before["source"], "local")
        self.assertEqual(before["rows"][0]["rank"], 0)
        self.assertGreater(after["rows"][0]["rank"], 0)
        self.assertEqual(after["rows"][1]["retrieval_query"], "保修多久？")
        self.assertIsNone(after["rows"][0]["answer"])
        self.assertEqual(after["config"]["corpus_sha256"], corpus.digest)

    def test_title_weight_breaks_a_body_match_tie_and_preserves_evidence(self):
        chunks = (Chunk("a.md", "附录", "欠压"), Chunk("b.md", "欠压", "附录"))
        baseline = BM25(chunks, title_weight=1).search("欠压", top_k=2)
        weighted = BM25(chunks, title_weight=2).search("欠压", top_k=2)
        self.assertEqual([hit["source"] for hit in baseline], ["a.md", "b.md"])
        self.assertEqual(weighted[0]["source"], "b.md")
        self.assertEqual(weighted[0]["body"], "附录")

    def test_cli_processes_all_forty_four_packaged_cases(self):
        with tempfile.TemporaryDirectory() as directory:
            db = Path(directory) / "runs.sqlite3"
            result = subprocess.run(
                [sys.executable, "-m", "rag_eval", "--db", str(db), "local", "--label", "本地基线"],
                cwd=Path(__file__).resolve().parents[1], capture_output=True, check=True,
            )
            run, = load_runs(db)
            self.assertEqual(json.loads(result.stdout)["ok"], 44)
        self.assertEqual(run["mode"], "retrieval")
        self.assertEqual(run["config"]["chunk_count"], 31)
        self.assertEqual(len(list(DEFAULT_KNOWLEDGE.glob("*.md"))), 3)
