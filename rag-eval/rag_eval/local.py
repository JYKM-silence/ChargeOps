import hashlib
import json
import math
import re
import unicodedata
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from time import perf_counter

from rag_eval.evaluation import Case, evaluate
from rag_eval.runner import DATA_DIR, build_run


DEFAULT_KNOWLEDGE = DATA_DIR / "knowledge"
TOKEN = re.compile(r"[a-z0-9]+(?:[-_][a-z0-9]+)*|[\u3400-\u4dbf\u4e00-\u9fff]+")


@dataclass(frozen=True)
class Chunk:
    source: str
    section: str
    body: str


@dataclass(frozen=True)
class Corpus:
    chunks: tuple[Chunk, ...]
    digest: str
    files: tuple[str, ...]


def load_corpus(directory: Path) -> Corpus:
    documents = {
        path.name: path.read_text(encoding="utf-8-sig")
        for path in sorted(directory.glob("*.md")) if path.is_file()
    }
    chunks = []
    for name, document in documents.items():
        section = ""
        lines = []
        for line in [*document.splitlines(), "## "]:
            if line.startswith("## "):
                body = "\n".join(lines).strip()
                if section and body:
                    chunks.append(Chunk(name, section, body))
                section = line[3:].strip()
                lines = []
            elif section:
                lines.append(line)
    if not chunks:
        raise ValueError(f"语料目录没有包含正文的 Markdown 二级章节：{directory}")
    snapshot = json.dumps(documents, ensure_ascii=False, sort_keys=True).encode("utf-8")
    return Corpus(tuple(chunks), hashlib.sha256(snapshot).hexdigest(), tuple(documents))


def _tokens(text: str):
    for match in TOKEN.finditer(unicodedata.normalize("NFKC", text).casefold()):
        term = match.group()
        if term.isascii() or len(term) == 1:
            yield term
        else:
            for index in range(len(term) - 1):
                yield term[index:index + 2]


class BM25:
    def __init__(self, chunks: tuple[Chunk, ...], *, title_weight: int = 2):
        if title_weight not in (1, 2):
            raise ValueError("标题词频权重需要是 1 或 2")
        self.chunks = chunks
        frequencies = defaultdict(list)
        lengths = []
        for index, chunk in enumerate(chunks):
            counts = Counter(_tokens(chunk.body))
            title_counts = Counter(_tokens(chunk.section))
            for term, frequency in title_counts.items():
                counts[term] += title_weight * frequency
            lengths.append(sum(counts.values()))
            for term, frequency in counts.items():
                frequencies[term].append((index, frequency))

        average_length = sum(lengths) / len(lengths) if any(lengths) else 1.0
        k1 = 1.2
        b = 0.75
        norms = [k1 * (1 - b + b * length / average_length) for length in lengths]
        self.postings = {}
        for term, postings in frequencies.items():
            idf = math.log1p((len(chunks) - len(postings) + 0.5) / (len(postings) + 0.5))
            self.postings[term] = [
                (index, idf * (frequency * (k1 + 1)) / (frequency + norms[index]))
                for index, frequency in postings
            ]

    def search(self, query: str, *, top_k: int, min_score: float = 0.0) -> list[dict]:
        if top_k < 1 or not math.isfinite(min_score) or min_score < 0:
            raise ValueError("Top-K 至少为 1，BM25 最低分应为非负数")
        scores = defaultdict(float)
        for term in sorted(set(_tokens(query))):
            for index, contribution in self.postings.get(term, ()):
                scores[index] += contribution
        candidates = [(index, score) for index, score in scores.items() if score >= min_score]
        candidates.sort(key=lambda item: (-item[1], item[0]))
        references = []
        for index, score in candidates[:top_k]:
            chunk = self.chunks[index]
            references.append({
                "source": chunk.source, "section": chunk.section, "score": score,
                "snippet": chunk.body[:160], "body": chunk.body,
            })
        return references


def run_local(
    cases: list[Case], corpus: Corpus, label: str, *, top_k: int,
    context: str = "none", min_score: float = 0.0, title_weight: int = 2,
) -> dict:
    if context not in ("none", "last-user"):
        raise ValueError("追问策略需要是 none 或 last-user")
    index = BM25(corpus.chunks, title_weight=title_weight)
    rows = []
    for case in cases:
        query = case.question
        if context == "last-user" and case.history:
            query = f"{case.history[-1]}。{query}"
        started = perf_counter()
        references = index.search(query, top_k=top_k, min_score=min_score)
        rows.append(evaluate(case, references, retrieval_query=query, latency_ms=(perf_counter() - started) * 1000))
    config = {
        "retriever": "BM25", "top_k": top_k, "min_score": min_score, "context": context,
        "title_weight": title_weight,
        "corpus_sha256": corpus.digest, "chunk_count": len(corpus.chunks), "files": list(corpus.files),
    }
    return build_run(label, "local", "retrieval", config, cases, rows)
