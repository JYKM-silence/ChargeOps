import hashlib
import json
import unicodedata
from dataclasses import asdict, dataclass
from pathlib import Path
from statistics import median


@dataclass(frozen=True)
class Case:
    id: str
    question: str
    expected: tuple[tuple[str, str], ...] = ()
    history: tuple[str, ...] = ()
    negative: bool = False
    answer_groups: tuple[tuple[str, ...], ...] = ()
    abstention: tuple[str, ...] = ()

    @property
    def group(self) -> str:
        if self.negative:
            return "negative"
        return "followup" if self.history else "single"


def _string(value: object) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValueError("需要非空文本")
    return value.strip()


def _array(value: object) -> list:
    if not isinstance(value, list):
        raise ValueError("需要数组")
    return value


def load_cases(path: Path) -> list[Case]:
    raw = json.loads(path.read_text(encoding="utf-8-sig"))
    if not isinstance(raw, dict) or raw.get("version") != 1 or not isinstance(raw.get("cases"), list):
        raise ValueError("题集需要 version=1 和 cases 数组")
    cases = []
    seen = set()
    for index, item in enumerate(raw["cases"], start=1):
        try:
            negative = item.get("negative", False)
            if not isinstance(negative, bool):
                raise ValueError("negative 需要布尔值")
            case = Case(
                id=_string(item["id"]),
                question=_string(item["question"]),
                expected=tuple((_string(ref["source"]), _string(ref["section"])) for ref in _array(item.get("expect", []))),
                history=tuple(_string(turn["text"]) for turn in _array(item.get("context", [])) if turn["role"] == "user"),
                negative=negative,
                answer_groups=tuple(
                    tuple(_string(word) for word in _array(group)) for group in _array(item.get("answer_groups", []))
                ),
                abstention=tuple(_string(word) for word in _array(item.get("abstention", []))),
            )
            if case.id in seen:
                raise ValueError(f"重复题号 {case.id}")
            if case.negative == bool(case.expected):
                raise ValueError("有答案题需要标注证据，无答案题的证据应为空")
            if any(not group for group in case.answer_groups) or (
                case.answer_groups and case.negative or case.abstention and not case.negative
            ):
                raise ValueError("回答检查规则与题型不匹配")
        except (AttributeError, KeyError, TypeError, ValueError) as exc:
            raise ValueError(f"第 {index} 道题的格式有误：{exc}") from exc
        cases.append(case)
        seen.add(case.id)
    if not cases:
        raise ValueError("题集至少需要一道题")
    return cases


def dataset_digest(cases: list[Case]) -> str:
    normalized = json.dumps([asdict(case) for case in cases], ensure_ascii=False, sort_keys=True)
    return hashlib.sha256(normalized.encode("utf-8")).hexdigest()


def _normalize(text: str) -> str:
    return "".join(unicodedata.normalize("NFKC", text).casefold().split())


def evaluate(
    case: Case, references: list[dict] | None = None, *, answer: str | None = None,
    retrieval_query: str | None = None, latency_ms: float | None = None,
    status: str = "ok", detail: str = "",
) -> dict:
    references = references or []
    rank = None
    false_recall = None
    answer_pass = None
    missing = []
    if status == "ok":
        if case.negative:
            false_recall = bool(references)
        else:
            rank = next((
                index for index, ref in enumerate(references, start=1)
                if (ref["source"], ref["section"]) in case.expected
            ), 0)
        groups = (case.abstention,) if case.abstention else case.answer_groups
        if answer is not None and groups:
            normalized = _normalize(answer)
            missing = [
                " / ".join(group) for group in groups
                if not any(_normalize(term) in normalized for term in group)
            ]
            answer_pass = not missing
    return {
        "case_id": case.id, "question": case.question, "group": case.group,
        "history": list(case.history), "expected": [list(ref) for ref in case.expected],
        "references": references, "answer": answer, "retrieval_query": retrieval_query,
        "latency_ms": latency_ms, "status": status, "detail": detail, "rank": rank,
        "false_recall": false_recall, "answer_pass": answer_pass, "missing": missing,
        "answer_groups": [list(group) for group in case.answer_groups],
        "abstention": list(case.abstention),
    }


def summarize(rows: list[dict]) -> dict:
    valid = [row for row in rows if row["status"] == "ok"]
    ranks = [row["rank"] for row in valid if row["rank"] is not None]
    negatives = [row["false_recall"] for row in valid if row["false_recall"] is not None]
    scored = [row["answer_pass"] for row in valid if row["answer_pass"] is not None]
    latency = [row["latency_ms"] for row in valid if row["latency_ms"] is not None]
    hits = sum(rank > 0 for rank in ranks)
    return {
        "total": len(rows), "ok": len(valid),
        "error": sum(row["status"] == "error" for row in rows),
        "skipped": sum(row["status"] == "skipped" for row in rows),
        "positive": len(ranks), "hits": hits, "negative": len(negatives), "scored": len(scored),
        "hit_at_k": hits / len(ranks) if ranks else None,
        "mrr_at_k": sum(1 / rank for rank in ranks if rank) / len(ranks) if ranks else None,
        "false_recall_rate": sum(negatives) / len(negatives) if negatives else None,
        "answer_pass_rate": sum(scored) / len(scored) if scored else None,
        "latency_p50_ms": median(latency) if latency else None,
    }


def compare(before: dict, after: dict) -> list[dict]:
    if any(before[key] != after[key] for key in ("dataset", "mode", "source")):
        raise ValueError("比较需要相同题集、模式和数据来源")
    after_rows = {row["case_id"]: row for row in after["rows"]}
    if {row["case_id"] for row in before["rows"]} != after_rows.keys():
        raise ValueError("两轮结果的题号不一致")
    changes = []
    for left in before["rows"]:
        right = after_rows[left["case_id"]]
        status_a, status_b = left["status"], right["status"]
        notes = []
        directions = set()
        if status_a == status_b == "ok":
            rank_a, rank_b = left["rank"], right["rank"]
            for label, a, b in (
                ("证据排名", (1 / rank_a if rank_a else 0) if rank_a is not None else None,
                 (1 / rank_b if rank_b else 0) if rank_b is not None else None),
                ("拒绝无关片段", not left["false_recall"] if left["false_recall"] is not None else None,
                 not right["false_recall"] if right["false_recall"] is not None else None),
                ("回答规则", left["answer_pass"], right["answer_pass"]),
            ):
                if a is not None and b is not None and a != b:
                    improved = b > a
                    directions.add("improvement" if improved else "regression")
                    notes.append(f"{label}{'改善' if improved else '退步'}")
            change = "mixed" if len(directions) > 1 else next(iter(directions), "unchanged")
        else:
            change = "unavailable"
            notes.append("至少一轮未完成，查看运行状态")
        changes.append({"case_id": left["case_id"], "change": change, "notes": notes,
                        "left": left, "right": right})
    return changes


def paired_summaries(changes: list[dict]) -> tuple[dict, dict]:
    shared = [item for item in changes if item["left"]["status"] == item["right"]["status"] == "ok"]
    return summarize([item["left"] for item in shared]), summarize([item["right"] for item in shared])
