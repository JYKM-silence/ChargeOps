import os
from pathlib import Path

import streamlit as st

from rag_eval.evaluation import compare, load_cases, paired_summaries, summarize
from rag_eval.local import DEFAULT_KNOWLEDGE, load_corpus, run_local
from rag_eval.runner import DEFAULT_CASES, demo_pair
from rag_eval.storage import DEFAULT_DB, load_runs, save_run


SOURCE = {"local": "本地 BM25", "live": "ChargeOps 接口", "demo": "模拟演示"}
MODE = {"retrieval": "只检索", "chat": "问答"}
GROUP = {"single": "单轮", "followup": "追问", "negative": "无答案"}
STATUS = {"ok": "成功", "error": "失败", "skipped": "跳过"}
CHANGE = {"all": "全部", "regression": "退步", "improvement": "改善", "mixed": "有升有降",
          "unchanged": "持平", "unavailable": "数据不完整", "miss": "漏检", "false_recall": "无答案误召回"}
CONTEXT = {"none": "只用当前问题", "last-user": "追加上一轮用户问题"}
METRICS = {
    "hit_at_k": "Hit@K", "mrr_at_k": "MRR@K", "false_recall_rate": "无答案题误召回率",
    "answer_pass_rate": "回答规则通过率", "latency_p50_ms": "中位响应耗时",
}


def run_name(run: dict) -> str:
    if run["source"] == "local":
        return f'{run["label"]} · {run["id"][:6]}'
    return f'{run["label"]} · {SOURCE[run["source"]]} · {MODE[run["mode"]]} · {run["id"][:7]}'


def metric_display(key: str, value: float | None) -> str:
    if value is None:
        return "—"
    if key == "latency_p50_ms":
        return f"{value:.2f} ms" if value < 10 else f"{value:.0f} ms"
    return f"{value:.3f}" if key == "mrr_at_k" else f"{value:.1%}"


def show_metrics(before: dict, after: dict | None, changes: list[dict]) -> None:
    a, b = paired_summaries(changes) if after else (before["summary"], before["summary"])
    if after:
        st.caption(f'两轮共同完成 {a["ok"]} 道题 · 指标使用相同样例计算')
    metrics = {key: title for key, title in METRICS.items()
               if before["mode"] == "chat" or key != "answer_pass_rate"}
    columns = st.columns(len(metrics))
    for column, (key, title) in zip(columns, metrics.items()):
        delta = None
        if key == "latency_p50_ms" and before["source"] == "local":
            title = "中位检索耗时"
        if after and a[key] is not None and b[key] is not None:
            difference = b[key] - a[key]
            if key == "latency_p50_ms" and round(difference, 2):
                delta = f"{difference:+.2f} ms"
            elif key == "mrr_at_k" and round(difference, 3):
                delta = f"{difference:+.3f}"
            elif key not in {"latency_p50_ms", "mrr_at_k"} and round(difference * 100, 1):
                delta = f"{difference * 100:+.1f} 个百分点"
        column.metric(
            title, metric_display(key, b[key]), delta,
            delta_color="inverse" if key in {"false_recall_rate", "latency_p50_ms"} else "normal",
        )
        if after:
            column.caption(f"A · {metric_display(key, a[key])}")
    answer_count = f' · 有评分规则的回答 {b["scored"]}' if before["mode"] == "chat" else ""
    st.caption(f'评分分母 · 有答案 {b["positive"]} · 无答案 {b["negative"]}{answer_count}')
    counters = []
    for name, run in (("A", before), ("B", after)):
        if run:
            summary = run["summary"]
            counters.append(
                f'{name} · 成功 {summary["ok"]}/{summary["total"]}'
                f' · 失败 {summary["error"]} · 跳过 {summary["skipped"]}'
            )
    st.caption("　|　".join(counters))


def show_groups(before: dict, after: dict | None, changes: list[dict]) -> None:
    groups = []
    for group, name in GROUP.items():
        if after:
            left, right = paired_summaries([item for item in changes if item["left"]["group"] == group])
        else:
            left = summarize([row for row in before["rows"] if row["group"] == group])
            right = None
        row = {"题型": name}
        for label, summary in (("A", left), ("B", right)):
            if summary is not None:
                row[f"{label} 成功"] = summary["ok"]
                row[f"{label} Hit@K"] = f'{summary["hits"]}/{summary["positive"]}' if summary["positive"] else "—"
                row[f"{label} MRR@K"] = metric_display("mrr_at_k", summary["mrr_at_k"])
                row[f"{label} 误召回率"] = metric_display("false_recall_rate", summary["false_recall_rate"])
        groups.append(row)
    with st.expander("按题型对比", expanded=True):
        st.dataframe(groups, hide_index=True, width="stretch")


def show_run_settings(before: dict, after: dict | None) -> None:
    with st.expander("本轮配置"):
        for name, run in (("A", before), ("B", after)):
            if run:
                st.write(f'{name} · {run["label"]} · {run["created_at"]}')
                st.json(run["config"], expanded=False)


def show_case(row: dict, label: str) -> None:
    st.subheader(label)
    st.caption(STATUS[row["status"]])
    if row["detail"]:
        st.text(row["detail"])
    if row["retrieval_query"]:
        st.markdown("**实际检索词**")
        st.text(row["retrieval_query"])
    if row["rank"] is not None:
        st.write(f'预期证据排名第 {row["rank"]} 位' if row["rank"] else "未找到标注证据")
    if row["false_recall"] is not None:
        st.write("返回了无关片段" if row["false_recall"] else "没有返回片段")
    for index, ref in enumerate(row["references"], start=1):
        score = f'{ref["score"]:.3f}' if ref.get("score") is not None else "—"
        with st.expander(f'{index} · {ref["section"]} · {score}', expanded=(index == 1)):
            st.text(ref["source"])
            if ref.get("body"):
                st.markdown(ref["body"])
            else:
                st.text(ref.get("snippet") or "无摘录")
    if row["answer"] is not None:
        st.markdown("**实际回答**")
        st.text(row["answer"])
    if row["answer_pass"] is not None:
        st.caption("规则通过" if row["answer_pass"] else "未命中规则 " + "；".join(row["missing"]))
    if row.get("history_answers"):
        with st.expander("本轮重放的对话"):
            for question, answer in zip(row["history"], row["history_answers"]):
                st.text(f"用户 · {question}")
                st.text(f"助手 · {answer}")


def evidence_status(row: dict) -> str:
    if row["status"] != "ok":
        return STATUS[row["status"]]
    if row["rank"] is not None:
        return f'第 {row["rank"]} 位' if row["rank"] else "漏检"
    return "有误召回" if row["false_recall"] else "无误召回"


def show_cases(before: dict, after: dict | None, changes: list[dict]) -> None:
    st.header("逐题检查")
    entries = changes if after else [
        {"case_id": row["case_id"], "change": "all", "notes": [], "left": row, "right": None}
        for row in before["rows"]
    ]
    controls = st.columns(2)
    group = controls[0].selectbox("题型", ["all", *GROUP], format_func=lambda key: GROUP.get(key, "全部"))
    filters = list(CHANGE) if after else ["all", "miss", "false_recall"]
    change = controls[1].selectbox("结果筛选", filters, format_func=CHANGE.get, key="changes")
    visible = {}
    table = []
    for item in entries:
        left, right = item["left"], item["right"]
        current = right or left
        outcomes = {"all", item["change"]}
        if current["rank"] == 0:
            outcomes.add("miss")
        if current["false_recall"]:
            outcomes.add("false_recall")
        if (group != "all" and left["group"] != group) or change not in outcomes:
            continue
        visible[item["case_id"]] = item
        row = {"题型": GROUP[left["group"]], "问题": left["question"], "A 证据": evidence_status(left)}
        if right:
            row["B 证据"] = evidence_status(right)
            row["变化"] = CHANGE[item["change"]]
        table.append(row)
    if not visible:
        st.info("当前筛选没有样例")
        return
    st.dataframe(table, width="stretch", hide_index=True, height=min(280, 40 + 35 * len(table)))
    selected = st.selectbox("样例", list(visible), format_func=lambda key: visible[key]["left"]["question"], key="case")
    item = visible[selected]
    left = item["left"]
    if left["expected"]:
        st.caption("预期证据 · " + " / ".join(f"{source} › {section}" for source, section in left["expected"]))
    else:
        st.caption("题集预期 · 知识库内无答案")
    if item["notes"]:
        st.caption("；".join(item["notes"]))
    if after:
        a, b = st.columns(2)
        with a:
            show_case(left, "A · 基线")
        with b:
            show_case(item["right"], "B · 对照")
    else:
        show_case(left, "评测明细")


def compatible(first: dict, second: dict) -> bool:
    return all(first[key] == second[key] for key in ("dataset", "source", "mode"))


def run_local_from_sidebar(database: Path, runs: list[dict]) -> list[dict]:
    with st.sidebar.expander("运行本地检索", expanded=not runs), st.form("local_config"):
        top_k = st.number_input("Top-K", min_value=1, max_value=50, value=4)
        min_score = st.number_input("BM25 最低分", min_value=0.0, step=0.5)
        title_weight = st.selectbox("标题词频权重", [2, 1], key="title_weight")
        context = st.selectbox("追问策略", list(CONTEXT), format_func=CONTEXT.get, key="local_context")
        submitted = st.form_submit_button("运行 44 题", key="run_local", type="primary", width="stretch")
    if not submitted:
        return runs
    label = f"{CONTEXT[context]} · K={top_k} · ≥{min_score:g} · 标题权重 {title_weight}"
    with st.spinner("正在检索手册和计算指标"):
        run = run_local(load_cases(DEFAULT_CASES), load_corpus(DEFAULT_KNOWLEDGE), label,
                        top_k=top_k, min_score=min_score, context=context, title_weight=title_weight)
        save_run(database, run)
    previous = next((item for item in runs if compatible(item, run)), None)
    st.session_state["run_a"] = (previous or run)["id"]
    st.session_state["run_b"] = run["id"] if previous else None
    return [run, *runs]


def main() -> None:
    st.set_page_config(page_title="ChargeOps RAG 评测工作台", layout="wide")
    st.title("ChargeOps RAG 评测工作台")
    database = Path(os.environ.get("RAG_EVAL_DB", DEFAULT_DB))
    runs = run_local_from_sidebar(database, load_runs(database))
    if not any(run["source"] == "demo" for run in runs):
        if st.sidebar.button("载入示例对比", key="load_demo"):
            demo_a, demo_b = demo_pair()
            for run in (demo_a, demo_b):
                save_run(database, run)
            st.session_state["run_a"] = demo_a["id"]
            st.session_state["run_b"] = demo_b["id"]
            st.rerun()
    if not runs:
        st.info("还没有评测记录。可在侧栏运行本地检索或载入示例。")
        return

    by_id = {run["id"]: run for run in runs}
    first = runs[1] if len(runs) > 1 and compatible(runs[0], runs[1]) else runs[0]
    if st.session_state.get("run_a") not in by_id:
        st.session_state["run_a"] = first["id"]
    a_id = st.sidebar.selectbox("A · 基线", list(by_id), key="run_a", format_func=lambda key: run_name(by_id[key]))
    before = by_id[a_id]
    candidates = [run["id"] for run in runs if run["id"] != a_id and compatible(before, run)]
    if "run_b" not in st.session_state or st.session_state["run_b"] not in [None, *candidates]:
        st.session_state["run_b"] = candidates[0] if candidates else None
    b_id = st.sidebar.selectbox(
        "B · 对照", [None, *candidates], key="run_b",
        format_func=lambda key: run_name(by_id[key]) if key else "只看 A",
    )
    after = by_id[b_id] if b_id else None
    changes = compare(before, after) if after else []
    if before["source"] == "demo":
        st.info("模拟演示 · 相似度和回答由固定样例生成。")
    elif before["source"] == "local":
        st.info(f'本地检索实测 · BM25 · {before["config"]["chunk_count"]} 个章节')
    show_metrics(before, after, changes)
    show_groups(before, after, changes)
    show_run_settings(before, after)
    show_cases(before, after, changes)


if __name__ == "__main__":
    main()
