import json
from datetime import datetime, timezone
from pathlib import Path
from time import perf_counter
from typing import Callable
from uuid import uuid4

from rag_eval.evaluation import Case, dataset_digest, evaluate, load_cases, summarize
from rag_eval.sources import ChargeOpsClient, SourceError


DATA_DIR = Path(__file__).resolve().parents[1] / "data"
DEFAULT_CASES = DATA_DIR / "chargeops-eval-set.json"


def run_cases(
    client: ChargeOpsClient, cases: list[Case], mode: str, progress: Callable[[int, int], None] | None = None,
) -> list[dict]:
    if mode not in ("retrieval", "chat"):
        raise ValueError("评测模式需要是 retrieval 或 chat")
    rows = []
    for index, case in enumerate(cases, start=1):
        started = perf_counter()
        history_answers = []
        try:
            if mode == "retrieval" and case.history:
                row = evaluate(case, status="skipped", detail="只检索接口接收单轮问题，追问使用问答模式")
            elif mode == "retrieval":
                references = client.search(case.question)
                row = evaluate(case, references, retrieval_query=case.question, latency_ms=(perf_counter() - started) * 1000)
            else:
                session_id = f"rag-eval-{uuid4()}"
                for question in case.history:
                    history_answers.append(client.chat(question, session_id)["answer"])
                started = perf_counter()
                data = client.chat(case.question, session_id)
                row = evaluate(case, **data, latency_ms=(perf_counter() - started) * 1000)
        except SourceError as exc:
            if exc.fatal:
                raise
            row = evaluate(case, status="error", detail=str(exc), latency_ms=(perf_counter() - started) * 1000)
        row["history_answers"] = history_answers
        rows.append(row)
        if progress is not None:
            progress(index, len(cases))
    return rows


def build_run(label: str, source: str, mode: str, config: dict, cases: list[Case], rows: list[dict]) -> dict:
    return {
        "id": uuid4().hex, "label": label, "source": source, "mode": mode,
        "created_at": datetime.now(timezone.utc).isoformat(), "dataset": dataset_digest(cases),
        "config": config, "rows": rows, "summary": summarize(rows),
    }


def demo_pair() -> tuple[dict, dict]:
    samples = json.loads((DATA_DIR / "demo.json").read_text(encoding="utf-8"))
    available = {case.id: case for case in load_cases(DEFAULT_CASES)}
    cases = [available[case_id] for case_id in samples]
    runs = []
    for label, top_k, threshold in (("演示 A · 阈值 0.45", 3, 0.45), ("演示 B · 阈值 0.65", 3, 0.65)):
        rows = []
        for case in cases:
            sample = samples[case.id]
            references = [ref for ref in sample["candidates"][:top_k] if ref["score"] >= threshold]
            probe = evaluate(case, references)
            supported = bool(probe["rank"]) or (case.negative and bool(references))
            answer = sample["answer_with_match"] if supported else sample["answer_without_match"]
            rows.append(evaluate(case, references, answer=answer, retrieval_query=sample.get("query", case.question)))
        runs.append(build_run(label, "demo", "chat", {"top_k": top_k, "threshold": threshold}, cases, rows))
    return runs[0], runs[1]
