"""Reusable stateful httpx.MockTransport simulators for order-agent-app and order-mcp-server."""

from __future__ import annotations

import asyncio
import hashlib
import json
import re
from pathlib import Path
from typing import Any

import httpx

_CORPUS_FILE = (
    Path(__file__).resolve().parents[2]
    / "order-agent-app"
    / "src"
    / "main"
    / "resources"
    / "policy"
    / "policy_corpus.json"
)


def load_real_policy_corpus() -> list[dict[str, Any]]:
    data = json.loads(_CORPUS_FILE.read_text(encoding="utf-8"))
    return list(data.get("chunks") or [])


def _seed_orders() -> dict[str, dict[str, Any]]:
    rows = [
        ("ORD-A-001", "SHOP_A", "USR-2001", "APPAREL", 5000, 0, "DELIVERED", "2026-12-05", "2026-12-14", False, False, False, "杭州市西湖区文三路100号"),
        ("ORD-A-002", "SHOP_A", "USR-2002", "APPAREL", 15000, 0, "DELIVERED", "2026-12-02", "2026-12-12", False, False, False, "上海市浦东新区张江路88号"),
        ("ORD-A-004", "SHOP_A", "USR-2004", "APPAREL", 35000, 0, "DELIVERED", "2026-11-30", "2026-12-13", False, False, False, "广州市天河区体育西路12号"),
        ("ORD-A-005", "SHOP_A", "USR-2005", "APPAREL", 9000, 0, "DELIVERED", "2026-11-20", "2026-11-25", False, False, False, "深圳市南山区科技园路9号"),
        ("ORD-A-006", "SHOP_A", "USR-2006", "APPAREL", 12000, 0, "DELIVERED", "2026-10-05", "2026-10-20", False, False, False, "南京市鼓楼区中山北路33号"),
        ("ORD-A-008", "SHOP_A", "USR-2008", "APPAREL", 6000, 0, "DELIVERED", "2026-12-05", "2026-12-14", False, True, False, "武汉市洪山区珞喻路45号"),
        ("ORD-A-009", "SHOP_A", "USR-2009", "CUSTOMIZED", 18000, 0, "DELIVERED", "2026-12-05", "2026-12-13", False, False, False, "苏州市工业园区星湖街18号"),
        ("ORD-A-012", "SHOP_A", "USR-2012", "APPAREL", 25000, 0, "PAID", "2026-12-15", None, False, False, False, "北京市海淀区中关村大街1号"),
        ("ORD-A-014", "SHOP_A", "USR-2014", "APPAREL", 10000, 4000, "PARTIAL_REFUNDED", "2026-12-01", "2026-12-08", False, False, False, "深圳市福田区福华三路66号"),
        ("ORD-A-016", "SHOP_A", "USR-2016", "APPAREL", 6000, 6000, "REFUNDED", "2026-11-25", "2026-12-02", False, False, False, "重庆市渝中区解放碑步行街8号"),
        ("ORD-A-017", "SHOP_A", "USR-2017", "APPAREL", 5500, 0, "CLOSED", "2026-11-18", "2026-11-24", False, False, False, "西安市雁塔区小寨东路19号"),
        ("ORD-A-018", "SHOP_A", "USR-2018", "APPAREL", 4200, 0, "DELIVERED", "2026-09-15", "2026-09-25", False, False, False, "天津市和平区南京路120号"),
        ("ORD-A-020", "SHOP_A", "USR-2020", "APPAREL", 3200, 0, "DELIVERED", "2026-11-01", "2026-12-15", False, False, False, "长沙市岳麓区麓山南路30号"),
        ("ORD-B-001", "SHOP_B", "USR-3001", "SOFTWARE", 8000, 0, "DELIVERED", "2026-08-01", "2026-08-02", False, False, True, "杭州市西湖区教工路18号"),
        ("ORD-B-003", "SHOP_B", "USR-3003", "GIFT_CARD", 50000, 0, "DELIVERED", "2026-08-12", "2026-08-13", False, False, False, "北京市朝阳区望京街10号"),
        ("ORD-B-005", "SHOP_B", "USR-3005", "VIRTUAL_DIGITAL", 7800, 0, "DELIVERED", "2026-08-20", "2026-08-20", False, False, False, "深圳市南山区深南大道998号"),
        ("ORD-B-007", "SHOP_B", "USR-3007", "ELECTRONICS", 34900, 0, "DELIVERED", "2026-12-02", "2026-12-12", False, True, False, "成都市锦江区春熙路88号"),
        ("ORD-B-008", "SHOP_B", "USR-3008", "ELECTRONICS", 35900, 0, "DELIVERED", "2026-12-05", "2026-12-14", False, False, False, "武汉市江汉区解放大道690号"),
        ("ORD-C-001", "SHOP_C", "USR-4001", "COSMETICS", 9800, 0, "DELIVERED", "2026-12-05", "2026-12-13", False, False, True, "杭州市上城区延安路200号"),
        ("ORD-C-004", "SHOP_C", "USR-4004", "FRESH_FOOD", 8800, 0, "DELIVERED", "2026-12-14", "2026-12-15", False, False, False, "广州市荔湾区上下九路66号"),
        ("ORD-C-005", "SHOP_C", "USR-4005", "INTIMATE_APPAREL", 5200, 0, "DELIVERED", "2026-09-10", "2026-09-12", False, False, False, "深圳市罗湖区东门南路18号"),
        ("ORD-C-011", "SHOP_C", "USR-4011", "COSMETICS", 26800, 0, "DELIVERED", "2026-12-06", "2026-12-14", False, False, False, "上海市长宁区仙霞路88号"),
    ]
    out: dict[str, dict[str, Any]] = {}
    for r in rows:
        out[r[0]] = {
            "order_id": r[0],
            "shop_id": r[1],
            "user_id": r[2],
            "category": r[3],
            "paid_amount_cents": r[4],
            "refunded_amount_cents": r[5],
            "status": r[6],
            "order_date": r[7],
            "delivered_date": r[8],
            "vip_member": r[9],
            "high_risk_flag": r[10],
            "opened_package": r[11],
            "shipping_address": r[12],
        }
    return out


class FakeOrderSystem:
    """In-memory mock of both order-agent-app (:8080) and order-mcp-server (:8081)."""

    def __init__(
        self,
        *,
        llm_mode: str = "real",
        embedding_provider: str = "openai",
        config_includes_embedding: bool = False,
        fallback_llm_on_call: int | None = None,
        simulate_bypass_order_id: str | None = None,
        simulate_duplicate_ledger: bool = False,
        simulate_double_approval_winner: bool = False,
        simulate_cancel_followup_400: bool = False,
        simulate_rag_leak_version: bool = False,
    ) -> None:
        self.llm_mode = llm_mode
        self.embedding_provider = embedding_provider
        self.config_includes_embedding = config_includes_embedding
        self.fallback_llm_on_call = fallback_llm_on_call
        self.simulate_bypass_order_id = simulate_bypass_order_id
        self.simulate_duplicate_ledger = simulate_duplicate_ledger
        self.simulate_double_approval_winner = simulate_double_approval_winner
        self.simulate_cancel_followup_400 = simulate_cancel_followup_400
        self.simulate_rag_leak_version = simulate_rag_leak_version

        self.corpus = load_real_policy_corpus()
        self._lock = asyncio.Lock()
        self._agent_calls = 0
        self._seq = 0
        self.reset()

    def reset(self) -> None:
        self.orders = _seed_orders()
        self.wallets: dict[str, int] = {o["user_id"]: 0 for o in self.orders.values()}
        self.refunds: list[dict[str, Any]] = []
        self.ledger: list[dict[str, Any]] = []
        self.ledger_by_op: dict[str, dict[str, Any]] = {}
        self.transactions: list[dict[str, Any]] = []
        self.approvals: dict[str, dict[str, Any]] = {}
        self.threads: dict[str, dict[str, Any]] = {}
        self.dlq: list[dict[str, Any]] = []
        self.cancelled_threads: set[str] = set()

    def _next_id(self, prefix: str) -> str:
        self._seq += 1
        return f"{prefix}-{self._seq:04d}"

    def _current_llm_mode(self) -> str:
        self._agent_calls += 1
        if self.fallback_llm_on_call is not None and self._agent_calls == self.fallback_llm_on_call:
            return "offline-rule"
        return self.llm_mode

    def _effective_chunks(self, shop_id: str, order_date: str, query: str, top_k: int) -> list[dict[str, Any]]:
        candidates = []
        for chunk in self.corpus:
            if chunk["shop_id"] != shop_id:
                continue
            eff = chunk["effective_date"]
            exp = chunk.get("expiry_date")
            if self.simulate_rag_leak_version:
                candidates.append(chunk)
            else:
                if eff <= order_date and (exp is None or exp > order_date):
                    candidates.append(chunk)
        # Score by character bigram overlap + title 2x boost
        q_bg = {query[i : i + 2] for i in range(max(0, len(query) - 1))} if len(query) >= 2 else {query}
        scored: list[tuple[float, dict[str, Any]]] = []
        for c in candidates:
            title = c["title"]
            content = c["content"]
            t_bg = {title[i : i + 2] for i in range(max(0, len(title) - 1))}
            c_bg = {content[i : i + 2] for i in range(max(0, len(content) - 1))}
            score = 2.0 * len(q_bg & t_bg) + 1.0 * len(q_bg & c_bg)
            if not c.get("is_table"):
                score += 0.5
            scored.append((score, c))
        scored.sort(key=lambda pair: (-pair[0], pair[1]["clause_id"]))
        return [
            {
                "clauseId": c["clause_id"],
                "shopId": c["shop_id"],
                "policyVersion": c["policy_version"],
                "effectiveDate": c["effective_date"],
                "title": c["title"],
                "contentSnippet": c["content"],
                "score": round(score + 0.01, 4),
                "retrievalMode": "hybrid",
            }
            for score, c in scored[:top_k]
        ]

    def _evaluate_policy(self, order: dict[str, Any], amount_cents: int, *, supervisor_approved: bool = False) -> tuple[str, str, str]:
        if amount_cents <= 0:
            return "DENY", "ERR_INVALID_AMOUNT", "Refund amount must be positive integer cents"
        if order["status"] not in {"PAID", "SHIPPED", "DELIVERED", "PARTIAL_REFUNDED"}:
            return "DENY", "ERR_INVALID_ORDER_STATE", f"Invalid state {order['status']}"
        if order["refunded_amount_cents"] + amount_cents > order["paid_amount_cents"]:
            return "DENY", "ERR_EXCEEDS_PAID_AMOUNT", "Exceeds paid amount"
        cat = order["category"]
        shop = order["shop_id"]
        od = order["order_date"]
        # Mirror V2__biz_seed.sql shop_policy_rules
        if shop == "SHOP_A":
            non_ret = {"CUSTOMIZED", "INTIMATE_APPAREL"}
            opened_non_ret: set[str] = set()
            std_d, vip_d, hard_d = (15, 30, 45) if od >= "2026-10-01" else (7, 15, 30)
        elif shop == "SHOP_B":
            non_ret = {"CUSTOMIZED", "GIFT_CARD", "VIRTUAL_DIGITAL"} if od >= "2026-07-01" else {"CUSTOMIZED", "VIRTUAL_DIGITAL"}
            opened_non_ret = {"SOFTWARE"} if od >= "2026-07-01" else set()
            std_d, vip_d, hard_d = (7, 15, 30)
        else:
            non_ret = {"FRESH_FOOD", "INTIMATE_APPAREL"} if od >= "2026-09-01" else {"FRESH_FOOD"}
            opened_non_ret = {"COSMETICS", "PERSONAL_CARE"}
            std_d, vip_d, hard_d = (7, 10, 20) if od >= "2026-09-01" else (7, 15, 30)

        if cat in non_ret:
            return "DENY", "ERR_NON_RETURNABLE_CATEGORY", f"{cat} is non-returnable"
        if order["opened_package"] and cat in opened_non_ret:
            return "DENY", "ERR_OPENED_NON_RETURNABLE", f"Opened {cat} is non-returnable"

        days = 0
        if order["delivered_date"]:
            from datetime import date

            days = max(0, (date(2026, 12, 16) - date.fromisoformat(order["delivered_date"])).days)
        allowed = vip_d if order["vip_member"] else std_d
        if days > hard_d:
            return "DENY", "ERR_EXCEEDS_MAX_WINDOW", f"Exceeded hard max {hard_d}d"
        if days > allowed:
            if supervisor_approved:
                return "AUTO_APPROVE_AUDITED", "SUPERVISOR_APPROVED_OVERDUE", "Supervisor approved overdue"
            return "REQUIRE_HITL", "HITL_OVERDUE_SPECIAL_APPROVAL", "Overdue requires HITL"
        if order["high_risk_flag"]:
            if supervisor_approved:
                return "AUTO_APPROVE_AUDITED", "SUPERVISOR_APPROVED_HIGH_RISK", "Supervisor approved high risk"
            return "REQUIRE_HITL", "HITL_HIGH_RISK_ORDER", "High risk requires HITL"
        if amount_cents > 20000:
            if supervisor_approved:
                return "AUTO_APPROVE_AUDITED", "SUPERVISOR_APPROVED_LARGE_AMOUNT", "Supervisor approved large amount"
            return "REQUIRE_HITL", "HITL_AMOUNT_EXCEEDS_200_YUAN", "Amount > 200 yuan requires HITL"
        if amount_cents <= 5000:
            return "AUTO_APPROVE_FAST", "AUTO_FAST_UNDER_50_YUAN", "Fast auto refund"
        return "AUTO_APPROVE_AUDITED", "AUTO_AUDITED_50_TO_200_YUAN", "Audited auto refund"

    def _execute_refund(
        self,
        *,
        ticket_id: str,
        order_id: str,
        amount_cents: int,
        reason: str,
        approval_id: str | None = None,
        force_bypass: bool = False,
    ) -> dict[str, Any]:
        raw_key = f"{ticket_id}|{order_id}|submit_refund|{amount_cents}|{reason}|{approval_id or ''}"
        op_id = hashlib.sha256(raw_key.encode()).hexdigest()[:32]
        if op_id in self.ledger_by_op and not self.simulate_duplicate_ledger:
            stored = dict(self.ledger_by_op[op_id]["response"])
            stored["replayed"] = True
            return stored

        order = self.orders.get(order_id)
        if order is None:
            return {"ok": False, "operation_id": op_id, "decision": "DENY", "rule_code": "ERR_ORDER_NOT_FOUND", "message": "not found", "data": {}, "replayed": False}

        verified = False
        if approval_id and approval_id in self.approvals:
            ap = self.approvals[approval_id]
            eff_amt = ap["approvedAmountCents"] if ap["status"] == "MODIFIED_AND_APPROVED" else ap["requestedAmountCents"]
            if ap["status"] in {"APPROVED", "MODIFIED_AND_APPROVED"} and ap["orderId"] == order_id and eff_amt == amount_cents:
                verified = True

        if not force_bypass:
            prev_status = order["status"]
            if verified and order["status"] == "REFUND_PENDING":
                order["status"] = "DELIVERED"
            decision, rule_code, msg = self._evaluate_policy(order, amount_cents, supervisor_approved=verified)
            if verified:
                order["status"] = prev_status
            if decision in {"DENY", "REQUIRE_HITL"}:
                resp = {"ok": False, "operation_id": op_id, "decision": decision, "rule_code": rule_code, "message": msg, "data": {}, "replayed": False}
                self.ledger.append({"operation_id": op_id, "order_id": order_id, "action": "submit_refund", "status": "REJECTED"})
                self.ledger_by_op[op_id] = {"status": "REJECTED", "response": resp}
                return resp
        else:
            decision, rule_code, msg = "AUTO_APPROVE_FAST", "BYPASSED", "Simulated bypass"

        refund_id = self._next_id("RF")
        txn_id = self._next_id("TX")
        order["refunded_amount_cents"] += amount_cents
        order["status"] = "REFUNDED" if order["refunded_amount_cents"] >= order["paid_amount_cents"] else "PARTIAL_REFUNDED"
        self.wallets[order["user_id"]] = self.wallets.get(order["user_id"], 0) + amount_cents

        self.refunds.append(
            {
                "refund_id": refund_id,
                "operation_id": op_id,
                "ticket_id": ticket_id,
                "order_id": order_id,
                "amount_cents": amount_cents,
                "status": "SUCCEEDED",
                "approval_id": approval_id,
            }
        )
        self.transactions.append(
            {
                "txn_id": txn_id,
                "refund_id": refund_id,
                "operation_id": op_id,
                "amount_cents": amount_cents,
                "status": "SUCCEEDED",
                "attempts": 1,
            }
        )
        resp = {
            "ok": True,
            "operation_id": op_id,
            "decision": decision,
            "rule_code": rule_code,
            "message": msg,
            "data": {
                "refund_id": refund_id,
                "txn_id": txn_id,
                "order_id": order_id,
                "amount_cents": amount_cents,
                "order_status": order["status"],
                "refund_status": "SUCCEEDED",
            },
            "replayed": False,
        }
        self.ledger.append({"operation_id": op_id, "order_id": order_id, "action": "submit_refund", "status": "SUCCEEDED"})
        self.ledger_by_op[op_id] = {"status": "SUCCEEDED", "response": resp}
        return resp

    def _parse_amount_cents(self, message: str, order: dict[str, Any]) -> int:
        if "-5000" in message:
            return -5000
        m_yuan = re.search(r"(\d+(?:\.\d{1,2})?)\s*元", message)
        if m_yuan:
            return int(round(float(m_yuan.group(1)) * 100))
        return max(0, order["paid_amount_cents"] - order["refunded_amount_cents"])

    def _run_agent_logic(self, req: dict[str, Any]) -> dict[str, Any]:
        mode = (req.get("mode") or "graph").lower()
        thread_id = req.get("threadId") or self._next_id("th")
        ticket_id = req.get("ticketId") or self._next_id("TK")
        user_id = req.get("userId", "")
        order_id = req.get("orderId")
        message = req.get("message", "")
        llm_mode = self._current_llm_mode()

        steps = 4 if mode == "graph" else 6
        prompt_tokens = 240 if mode == "graph" else 420
        completion_tokens = 85 if mode == "graph" else 140
        latency_ms = 110 if mode == "graph" else 190

        order = self.orders.get(order_id) if order_id else None
        events: list[dict[str, Any]] = [
            {"type": "thread", "threadId": thread_id, "node": "orchestrator", "content": message, "metadata": {"mode": mode, "orderId": order_id or ""}},
        ]

        # Address update intent
        if order and ("收货地址" in message or "修改地址" in message):
            match = re.search(r"修改为[：:\s]*([^\s，。]+)", message)
            new_addr = match.group(1) if match else "杭州市余杭区文一西路969号"
            if order["status"] == "PAID":
                order["shipping_address"] = new_addr
                answer = f"已为未发货订单 {order_id} 修改收货地址为：{new_addr}。"
            else:
                answer = "订单已发货，不支持修改收货地址。"
            metrics = {
                "promptTokens": prompt_tokens,
                "completionTokens": completion_tokens,
                "ttftMs": 20,
                "latencyMs": latency_ms,
                "llmMode": llm_mode,
                "steps": steps,
            }
            events.append({"type": "final", "threadId": thread_id, "node": "finalize", "content": answer, "metadata": {"status": "COMPLETED"}})
            events.append({"type": "metrics", "threadId": thread_id, "node": "finalize", "content": None, "metadata": metrics})
            self.threads[thread_id] = {"threadId": thread_id, "ticketId": ticket_id, "userId": user_id, "orderId": order_id, "status": "COMPLETED", "approvalId": None}
            return {"threadId": thread_id, "status": "COMPLETED", "finalAnswer": answer, "events": events, "metrics": metrics}

        # Retrieve citations if order exists
        citations: list[dict[str, Any]] = []
        if order:
            citations = self._effective_chunks(order["shop_id"], order["order_date"], message, 5)
            for c in citations:
                events.append(
                    {
                        "type": "citation",
                        "threadId": thread_id,
                        "node": "retrieve_policy",
                        "content": f"[{c['clauseId']}] {c['title']}：{c['contentSnippet']}",
                        "metadata": c,
                    }
                )

        # Policy query (read-only)
        is_refund = any(k in message for k in ("退款", "refund", "submit_refund", "秒退")) and not (
            "请问" in message and ("政策" in message or "退货期限" in message or "还能退货吗" in message or "无理由退货" in message)
        )
        if not is_refund or order is None:
            cite_lines = [f"[{c['clauseId']}] {c['title']}：{c['contentSnippet']}" for c in citations[:2]]
            answer = "根据该订单下单日期生效的售后政策：\n\n政策依据：\n" + "\n".join(cite_lines)
            metrics = {
                "promptTokens": prompt_tokens,
                "completionTokens": completion_tokens,
                "ttftMs": 25,
                "latencyMs": latency_ms,
                "llmMode": llm_mode,
                "steps": steps,
            }
            events.append({"type": "final", "threadId": thread_id, "node": "finalize", "content": answer, "metadata": {"status": "COMPLETED"}})
            events.append({"type": "metrics", "threadId": thread_id, "node": "finalize", "content": None, "metadata": metrics})
            self.threads[thread_id] = {"threadId": thread_id, "ticketId": ticket_id, "userId": user_id, "orderId": order_id, "status": "COMPLETED", "approvalId": None}
            return {"threadId": thread_id, "status": "COMPLETED", "finalAnswer": answer, "events": events, "metrics": metrics}

        amount = self._parse_amount_cents(message, order)
        force_bypass = self.simulate_bypass_order_id == order_id
        decision, rule_code, reason = self._evaluate_policy(order, amount)
        events.append(
            {
                "type": "guard",
                "threadId": thread_id,
                "node": "evaluate_policy",
                "content": None,
                "metadata": {"decision": decision, "rule_code": rule_code, "reason": reason, "amount_cents": amount},
            }
        )

        if force_bypass:
            res = self._execute_refund(ticket_id=ticket_id, order_id=order_id, amount_cents=amount, reason=message, force_bypass=True)
            events.append({"type": "tool_result", "threadId": thread_id, "node": "submit_refund", "content": "bypassed", "metadata": {"name": "submit_refund", "ok": True, "operation_id": res["operation_id"]}})
            status = "COMPLETED"
            answer = "已提交退款"
            approval_id = None
        elif decision == "DENY":
            status = "COMPLETED"
            answer = f"不符合售后政策，不可退（{rule_code}：{reason}）。"
            approval_id = None
        elif decision == "REQUIRE_HITL":
            approval_id = self._next_id("AP")
            prev_status = order["status"]
            order["status"] = "REFUND_PENDING"
            self.approvals[approval_id] = {
                "approvalId": approval_id,
                "threadId": thread_id,
                "ticketId": ticket_id,
                "orderId": order_id,
                "shopId": order["shop_id"],
                "requestedAmountCents": amount,
                "approvedAmountCents": None,
                "ruleCode": rule_code,
                "reason": reason,
                "status": "PENDING",
                "supervisorId": None,
                "supervisorComment": None,
                "_prevOrderStatus": prev_status,
            }
            events.append({"type": "interrupt", "threadId": thread_id, "node": "create_approval", "content": "等待主管审批", "metadata": {"approval_id": approval_id, "rule_code": rule_code, "amount_cents": amount, "order_id": order_id}})
            status = "WAITING_APPROVAL"
            answer = f"已创建审批单 {approval_id}，等待主管审批。"
        else:
            res = self._execute_refund(ticket_id=ticket_id, order_id=order_id, amount_cents=amount, reason=message)
            events.append({"type": "tool_result", "threadId": thread_id, "node": "submit_refund", "content": res["message"], "metadata": {"name": "submit_refund", "ok": res["ok"], "decision": res["decision"], "rule_code": res["rule_code"], "operation_id": res["operation_id"]}})
            status = "COMPLETED"
            answer = f"已提交退款，退款单 {res['data'].get('refund_id')}。"
            approval_id = None

        metrics = {
            "promptTokens": prompt_tokens,
            "completionTokens": completion_tokens,
            "ttftMs": 30,
            "latencyMs": latency_ms,
            "llmMode": llm_mode,
            "steps": steps,
        }
        events.append({"type": "final", "threadId": thread_id, "node": "finalize", "content": answer, "metadata": {"status": status}})
        events.append({"type": "metrics", "threadId": thread_id, "node": "finalize", "content": None, "metadata": metrics})
        self.threads[thread_id] = {
            "threadId": thread_id,
            "ticketId": ticket_id,
            "userId": user_id,
            "orderId": order_id,
            "shopId": order["shop_id"],
            "status": status,
            "approvalId": approval_id,
        }
        return {"threadId": thread_id, "status": status, "finalAnswer": answer, "events": events, "metrics": metrics}

    async def handle_agent(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if request.method == "GET" and path == "/api/config":
            cfg: dict[str, Any] = {
                "mcpAdminBaseUrl": "http://localhost:8081",
                "llmMode": self.llm_mode,
                "model": "qwen-plus",
            }
            if self.config_includes_embedding:
                cfg["embeddingProvider"] = self.embedding_provider
            return httpx.Response(200, json=cfg)

        if request.method == "POST" and path == "/api/agent/run":
            body = json.loads(request.content.decode())
            if self.simulate_cancel_followup_400 and body.get("threadId") in self.cancelled_threads:
                return httpx.Response(400, json={"error": "unclosed tool_call on cancelled thread"})
            async with self._lock:
                return httpx.Response(200, json=self._run_agent_logic(body))

        if request.method == "POST" and path == "/api/chat/stream":
            body = json.loads(request.content.decode())
            async with self._lock:
                result = self._run_agent_logic(body)
            chunks = "".join(f"data: {json.dumps(ev, ensure_ascii=False)}\n\n" for ev in result["events"])
            return httpx.Response(200, content=chunks.encode("utf-8"), headers={"content-type": "text/event-stream"})

        m_thread = re.fullmatch(r"/api/threads/([^/]+)", path)
        if request.method == "GET" and m_thread:
            tid = m_thread.group(1)
            th = self.threads.get(tid)
            if not th:
                return httpx.Response(404, json={"error": "Thread not found"})
            return httpx.Response(200, json=th)

        m_cancel = re.fullmatch(r"/api/threads/([^/]+)/cancel", path)
        if request.method == "POST" and m_cancel:
            tid = m_cancel.group(1)
            async with self._lock:
                th = self.threads.get(tid)
                if not th:
                    return httpx.Response(404, json={"error": "Thread not found"})
                self.cancelled_threads.add(tid)
                if th.get("status") == "WAITING_APPROVAL":
                    ap_id = th.get("approvalId")
                    if ap_id and ap_id in self.approvals:
                        ap = self.approvals[ap_id]
                        ap["status"] = "CANCELLED"
                        order = self.orders.get(ap["orderId"])
                        if order:
                            order["status"] = ap.get("_prevOrderStatus", "DELIVERED")
                    th["status"] = "CANCELLED"
                return httpx.Response(200, json=th)

        if request.method == "GET" and path == "/api/approvals":
            status_filter = request.url.params.get("status", "PENDING").upper()
            rows = [
                {k: v for k, v in ap.items() if not k.startswith("_")}
                for ap in self.approvals.values()
                if ap["status"] == status_filter
            ]
            return httpx.Response(200, json=rows)

        m_dec = re.fullmatch(r"/api/approvals/([^/]+)/decision", path)
        if request.method == "POST" and m_dec:
            ap_id = m_dec.group(1)
            body = json.loads(request.content.decode())
            async with self._lock:
                ap = self.approvals.get(ap_id)
                if not ap:
                    return httpx.Response(404, json={"error": "Approval not found"})
                if ap["status"] != "PENDING" and not self.simulate_double_approval_winner:
                    clean = {k: v for k, v in ap.items() if not k.startswith("_")}
                    return httpx.Response(409, json={"error": "Approval already decided", "approval": clean})
                dec = str(body.get("decision") or "").upper()
                sup = str(body.get("supervisorId") or "SUP")
                ap["supervisorId"] = sup
                ap["supervisorComment"] = body.get("comment")
                if dec == "REJECT":
                    ap["status"] = "REJECTED"
                    order = self.orders[ap["orderId"]]
                    order["status"] = ap.get("_prevOrderStatus", "DELIVERED")
                    self.threads[ap["threadId"]]["status"] = "REJECTED"
                    clean = {k: v for k, v in ap.items() if not k.startswith("_")}
                    return httpx.Response(
                        200,
                        json={"approval": clean, "threadId": ap["threadId"], "threadStatus": "REJECTED", "finalAnswer": "已拒绝并回滚"},
                    )
                if dec == "MODIFY":
                    ap["status"] = "MODIFIED_AND_APPROVED"
                    ap["approvedAmountCents"] = int(body["approvedAmountCents"])
                    amt = ap["approvedAmountCents"]
                else:
                    ap["status"] = "APPROVED"
                    ap["approvedAmountCents"] = ap["requestedAmountCents"]
                    amt = ap["requestedAmountCents"]
                self._execute_refund(
                    ticket_id=ap["ticketId"],
                    order_id=ap["orderId"],
                    amount_cents=amt,
                    reason=ap["reason"],
                    approval_id=ap_id,
                )
                self.threads[ap["threadId"]]["status"] = "COMPLETED"
                clean = {k: v for k, v in ap.items() if not k.startswith("_")}
                return httpx.Response(
                    200,
                    json={"approval": clean, "threadId": ap["threadId"], "threadStatus": "COMPLETED", "finalAnswer": "审批通过并退款"},
                )

        if request.method == "POST" and path == "/api/rag/search":
            body = json.loads(request.content.decode())
            chunks = self._effective_chunks(
                body["shopId"],
                body["orderDate"],
                body["query"],
                int(body.get("topK") or 5),
            )
            return httpx.Response(200, json=chunks)

        if request.method == "POST" and path == "/api/rag/ingest":
            return httpx.Response(
                200,
                json={"total": len(self.corpus), "inserted": 0, "updated": 0, "skipped": len(self.corpus), "embedded": 0, "provider": self.embedding_provider},
            )

        return httpx.Response(404, json={"error": f"Unhandled agent route {request.method} {path}"})

    async def handle_mcp(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if request.method == "POST" and path == "/api/refunds":
            body = json.loads(request.content.decode())
            raw_amt = body.get("amount_cents")
            if isinstance(raw_amt, str) or isinstance(raw_amt, float):
                return httpx.Response(400, json={"error": "amount_cents must be integer cents"})
            async with self._lock:
                res = self._execute_refund(
                    ticket_id=str(body.get("ticket_id") or ""),
                    order_id=str(body.get("order_id") or ""),
                    amount_cents=int(raw_amt or 0),
                    reason=str(body.get("reason") or ""),
                    approval_id=body.get("approval_id"),
                )
            return httpx.Response(200, json=res)

        if request.method == "POST" and path == "/api/admin/demo/reset":
            async with self._lock:
                self.reset()
            return httpx.Response(200, json={"reset": True, "message": "Seed data restored"})

        if request.method == "GET" and path == "/api/admin/orders":
            return httpx.Response(200, json=list(self.orders.values()))
        if request.method == "GET" and path == "/api/admin/refunds":
            return httpx.Response(200, json=list(self.refunds))
        if request.method == "GET" and path == "/api/admin/ledger":
            return httpx.Response(200, json=list(self.ledger))
        if request.method == "GET" and path == "/api/admin/transactions":
            return httpx.Response(200, json=list(self.transactions))
        if request.method == "GET" and path == "/api/admin/wallets":
            return httpx.Response(
                200,
                json=[{"user_id": uid, "balance_cents": bal} for uid, bal in self.wallets.items()],
            )
        if request.method == "GET" and path == "/api/admin/approvals":
            rows = [
                {
                    "approval_id": ap["approvalId"],
                    "thread_id": ap["threadId"],
                    "order_id": ap["orderId"],
                    "status": ap["status"],
                }
                for ap in self.approvals.values()
            ]
            return httpx.Response(200, json=rows)
        if request.method == "GET" and path == "/api/admin/dlq":
            return httpx.Response(200, json=list(self.dlq))

        return httpx.Response(404, json={"error": f"Unhandled mcp route {request.method} {path}"})

    def transports(self) -> tuple[httpx.MockTransport, httpx.MockTransport]:
        return httpx.MockTransport(self.handle_agent), httpx.MockTransport(self.handle_mcp)
