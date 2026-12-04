import argparse
import json
import math
import os
import sqlite3
import sys
from pathlib import Path

from rag_eval.evaluation import load_cases
from rag_eval.local import DEFAULT_KNOWLEDGE, load_corpus, run_local
from rag_eval.runner import DEFAULT_CASES, build_run, demo_pair, run_cases
from rag_eval.sources import ChargeOpsClient, SourceError
from rag_eval.storage import DEFAULT_DB, save_run


def main() -> int:
    parser = argparse.ArgumentParser(description="ChargeOps RAG 批量评测")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="SQLite 路径，放在子命令前")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("demo", help="保存两轮固定的演示数据")
    local = commands.add_parser("local", help="以本地 Markdown 语料实测 BM25 检索")
    local.add_argument("--label", required=True)
    local.add_argument("--cases", type=Path, default=DEFAULT_CASES)
    local.add_argument("--knowledge-dir", type=Path, default=DEFAULT_KNOWLEDGE)
    local.add_argument("--top-k", type=int, default=4)
    local.add_argument("--context", choices=("none", "last-user"), default="none")
    local.add_argument("--min-score", type=float, default=0.0)
    local.add_argument("--title-weight", type=int, choices=(1, 2), default=2, help="标题词频权重，1 可复现原基线")
    live = commands.add_parser("run", help="评测运行中的 ChargeOps")
    live.add_argument("--url", default="http://127.0.0.1:8081")
    live.add_argument("--cases", type=Path, default=DEFAULT_CASES)
    live.add_argument("--label", required=True)
    live.add_argument("--mode", choices=("retrieval", "chat"), default="retrieval")
    live.add_argument("--top-k", type=int, help="记录服务端当前 Top-K")
    live.add_argument("--threshold", type=float, help="记录服务端当前相似度阈值")
    live.add_argument("--timeout", type=float, default=60, help="单个 HTTP 请求超时秒数")
    args = parser.parse_args()
    try:
        if args.command != "demo" and not args.label.strip():
            raise ValueError("轮次名称需要非空文本")
        if args.command == "demo":
            runs = demo_pair()
        elif args.command == "local":
            runs = (run_local(
                load_cases(args.cases), load_corpus(args.knowledge_dir), args.label.strip(),
                top_k=args.top_k, min_score=args.min_score, context=args.context, title_weight=args.title_weight,
            ),)
        else:
            if args.top_k is not None and args.top_k < 1:
                raise ValueError("Top-K 至少为 1")
            if args.threshold is not None and (not math.isfinite(args.threshold) or not 0 <= args.threshold <= 1):
                raise ValueError("相似度阈值需要在 0 到 1 之间")
            client = ChargeOpsClient(args.url, os.environ.get("CHARGEOPS_ADMIN_TOKEN", ""), args.timeout)
            cases = load_cases(args.cases)
            rows = run_cases(client, cases, args.mode, lambda i, count: print(f"{i}/{count}", file=sys.stderr))
            config = {"url": client.base_url, "top_k": args.top_k, "threshold": args.threshold}
            runs = (build_run(args.label.strip(), "live", args.mode, config, cases, rows),)
        for run in runs:
            save_run(args.db, run)
            print(json.dumps({"id": run["id"], "label": run["label"], **run["summary"]}, ensure_ascii=False))
        if any(run["summary"]["error"] for run in runs):
            return 2
    except (OSError, SourceError, ValueError, sqlite3.Error) as exc:
        print(f"评测失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    raise SystemExit(main())
