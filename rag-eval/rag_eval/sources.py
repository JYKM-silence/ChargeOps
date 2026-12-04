import json
import math
from http.client import HTTPException
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener


AI_NOT_ENABLED = "AI 助手未启用，请联系部署人员配置模型"
AI_UNAVAILABLE = "AI 助手暂时不可用，请稍后重试或手工录入"


class SourceError(Exception):
    def __init__(self, message: str, *, fatal: bool = False):
        super().__init__(message)
        self.fatal = fatal


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _references(value: object) -> list[dict]:
    if not isinstance(value, list):
        raise SourceError("响应缺少知识片段列表")
    for ref in value:
        if not isinstance(ref, dict) or any(not isinstance(ref.get(key), str) for key in ("source", "section")):
            raise SourceError("知识片段缺少 source 或 section")
        score = ref.get("score")
        if score is not None and (type(score) not in (int, float) or not math.isfinite(score)):
            raise SourceError("知识片段相似度无效")
        if ref.get("snippet") is not None and not isinstance(ref["snippet"], str):
            raise SourceError("知识片段摘录格式有误")
    return [{key: ref.get(key) for key in ("source", "section", "score", "snippet")} for ref in value]


class ChargeOpsClient:
    def __init__(self, base_url: str, token: str, timeout: float = 60):
        parsed = urlsplit(base_url)
        loopback = parsed.hostname in {"localhost", "127.0.0.1", "::1"}
        if (
            not parsed.hostname or parsed.username is not None or parsed.password is not None
            or parsed.query or parsed.fragment or (parsed.scheme != "https" and not (parsed.scheme == "http" and loopback))
        ):
            raise ValueError("ChargeOps 地址使用本机 HTTP 或 HTTPS，地址中只填写服务地址")
        if not token.strip():
            raise ValueError("请设置 CHARGEOPS_ADMIN_TOKEN")
        if not math.isfinite(timeout) or timeout <= 0:
            raise ValueError("超时需要是大于零的秒数")
        self.base_url = base_url.rstrip("/")
        self._token = token.strip()
        self.timeout = timeout
        self._http = build_opener(ProxyHandler({}), _NoRedirect())

    def _request(self, path: str, body: dict | None = None) -> object:
        headers = {"token": self._token, "Accept": "application/json"}
        data = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        request = Request(self.base_url + "/api/admin/ai-ops" + path, data, headers)
        try:
            with self._http.open(request, timeout=self.timeout) as response:
                envelope = json.load(response)
        except HTTPError as exc:
            exc.close()
            raise SourceError(
                f"ChargeOps 返回 HTTP {exc.code}", fatal=exc.code in (301, 302, 303, 307, 308, 401, 403, 404),
            ) from exc
        except URLError as exc:
            fatal = isinstance(exc.reason, ConnectionRefusedError)
            raise SourceError("无法连接 ChargeOps，请检查服务状态和地址", fatal=fatal) from exc
        except (OSError, HTTPException) as exc:
            raise SourceError("读取 ChargeOps 响应超时或中断") from exc
        except (UnicodeError, json.JSONDecodeError) as exc:
            raise SourceError("ChargeOps 未返回有效 JSON") from exc
        if not isinstance(envelope, dict) or envelope.get("code") not in (0, 1):
            raise SourceError("ChargeOps 响应结构与接口约定不符", fatal=True)
        if envelope["code"] == 0:
            message = envelope.get("msg")
            if message == AI_NOT_ENABLED:
                raise SourceError(AI_NOT_ENABLED, fatal=True)
            if message == AI_UNAVAILABLE:
                raise SourceError(AI_UNAVAILABLE)
            raise SourceError("ChargeOps 业务请求失败（code=0）")
        return envelope.get("data")

    def search(self, question: str) -> list[dict]:
        return _references(self._request("/knowledge/search?" + urlencode({"query": question})))

    def chat(self, question: str, session_id: str) -> dict:
        data = self._request("/chat", {"question": question, "sessionId": session_id})
        if (
            not isinstance(data, dict) or not isinstance(data.get("answer"), str)
            or not data["answer"].strip() or not isinstance(data.get("retrievalQuery"), str)
            or data.get("sessionId") != session_id
        ):
            raise SourceError("ChargeOps 问答响应缺少回答、检索词或所属会话")
        return {"answer": data["answer"], "retrieval_query": data["retrievalQuery"],
                "references": _references(data.get("references"))}
