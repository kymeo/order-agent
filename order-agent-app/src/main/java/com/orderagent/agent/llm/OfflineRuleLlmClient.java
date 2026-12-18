package com.orderagent.agent.llm;

import com.orderagent.agent.advisor.LlmCallContext;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic offline rule extractor and ReAct step planner used when llmMode=offline-rule
 * or the real model is unavailable.
 */
public class OfflineRuleLlmClient implements AgentLlmClient {

    private static final Pattern YUAN = Pattern.compile("(?<![\\d.])(-?\\d+(?:\\.\\d+)?)\\s*元");
    private static final Pattern CENTS = Pattern.compile(
            "(?<!\\d:)(?<!\\d点)(?<![\\d.])(-?\\d+(?:\\.\\d+)?)\\s*分(?![钟享析数类期批])");

    @Override
    public String mode() {
        return "offline-rule";
    }

    @Override
    public String model() {
        return "offline-rule";
    }

    @Override
    public Proposal analyze(String message, String orderSummary) {
        String text = message == null ? "" : message;
        String intent;
        if (containsAny(text, "退款", "退货", "退钱", "退费")) {
            intent = "REFUND";
        } else if (isAddressUpdateMessage(text)) {
            intent = "UPDATE_ADDRESS";
        } else if (containsAny(text, "物流", "快递", "发货", "到哪")) {
            intent = "LOGISTICS_QUERY";
        } else if (containsAny(text, "政策", "规则", "几天", "能退吗", "可以退吗", "拆封")) {
            intent = "POLICY_QUERY";
        } else {
            intent = "OTHER";
        }
        Long amount = extractAmountCents(text);
        String reason = extractReason(text);
        String newAddress = "UPDATE_ADDRESS".equals(intent) ? extractAddress(text) : null;
        return new Proposal(intent, amount, reason, text, newAddress, new Usage(0, 0), "offline-rule");
    }

    @Override
    public ReactAction reactStep(String message, String scratchpad, LlmCallContext callContext) {
        String text = message == null ? "" : message;
        String pad = scratchpad == null ? "" : scratchpad;
        Proposal proposal = analyze(text, "");
        String orderId = extractTag(pad, "ORDER_ID");
        String resumedApprovalId = extractTag(pad, "RESUMED_APPROVAL_ID");
        Long approvedOverride = parseLongOrNull(extractTag(pad, "APPROVED_AMOUNT_CENTS"));

        if (!orderId.isBlank() && !pad.contains("OBSERVATION[get_order]:")) {
            return action("先查询订单上下文与下单日期", "get_order", Map.of("order_id", orderId));
        }
        String orderObs = lastObservation(pad, "get_order");
        if (!orderObs.isEmpty() && orderObs.contains("ok=false")) {
            return finish("订单不存在，终止处理",
                    "未找到订单 " + orderId + "（" + field(orderObs, "rule_code") + "），无法处理本次申请。");
        }

        if (!resumedApprovalId.isBlank()) {
            String submitObs = lastObservation(pad, "submit_refund");
            if (submitObs.isEmpty()) {
                long amount = approvedOverride != null ? approvedOverride : resolveRefundAmount(proposal, orderObs);
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("order_id", orderId);
                args.put("amount_cents", amount);
                args.put("reason", proposal.reason());
                args.put("approval_id", resumedApprovalId);
                return action("主管审批已通过，提交退款并携带审批单号", "submit_refund", args);
            }
            return finishFromSubmit(submitObs, approvedOverride != null
                    ? approvedOverride : resolveRefundAmount(proposal, orderObs));
        }

        if (isAddressUpdateMessage(text)) {
            if (orderId.isBlank()) {
                return finish("缺少订单号", "请提供需要修改收货地址的订单号。");
            }
            String addrObs = lastObservation(pad, "update_shipping_address");
            if (addrObs.isEmpty()) {
                return action("调用地址修改工具并由 PolicyGuard 校验状态", "update_shipping_address",
                        Map.of("order_id", orderId, "new_address", extractAddress(text)));
            }
            if (addrObs.contains("ok=true")) {
                return finish("地址已更新", "已为您更新订单 " + orderId + " 的收货地址。");
            }
            return finish("地址不可修改", "收货地址修改失败（" + field(addrObs, "rule_code")
                    + "）：" + field(addrObs, "message"));
        }

        String shopId = field(orderObs, "shop_id");
        String orderDate = field(orderObs, "order_date");
        if (!shopId.isBlank() && !orderDate.isBlank() && !pad.contains("OBSERVATION[retrieve_policy]:")) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("query", proposal.policyQuery());
            args.put("shop_id", shopId);
            args.put("order_date", orderDate);
            return action("按店铺与下单日检索生效售后政策条款", "retrieve_policy", args);
        }

        if ("LOGISTICS_QUERY".equals(proposal.intent())) {
            if (!orderId.isBlank() && !pad.contains("OBSERVATION[get_refund_status]:")) {
                return action("查询订单物流与退款状态", "get_refund_status", Map.of("order_id", orderId));
            }
            return finish("返回订单物流状态", "已查询订单 " + orderId + " 当前状态：" + field(orderObs, "status") + "。");
        }

        if (!"REFUND".equals(proposal.intent())) {
            return finish("已检索售后政策，给出依据回答", "已根据店铺历史生效政策为您检索到相关售后条款，详见下方政策依据。");
        }

        if (orderId.isBlank()) {
            return finish("缺少订单号", "缺少订单号，无法提交退款申请，请提供需要售后的订单号。");
        }

        String evalObs = lastObservation(pad, "evaluate_refund_policy");
        long requestedAmount = resolveRefundAmount(proposal, orderObs);
        if (evalObs.isEmpty()) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("order_id", orderId);
            args.put("amount_cents", requestedAmount);
            args.put("reason", proposal.reason());
            return action("调用 PolicyGuard 评估退款政策与金额档位", "evaluate_refund_policy", args);
        }

        String decision = field(evalObs, "decision");
        String ruleCode = field(evalObs, "rule_code");
        if ("DENY".equals(decision)) {
            return finish("政策判定不可退，零写入结束",
                    "该退款申请不符合售后政策，不可退（规则 " + ruleCode + "：" + field(evalObs, "reason")
                            + "）。未产生任何退款或账务变更。");
        }
        if ("REQUIRE_HITL".equals(decision)) {
            if (!pad.contains("OBSERVATION[create_approval_task]:")) {
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("order_id", orderId);
                args.put("amount_cents", requestedAmount);
                args.put("rule_code", ruleCode);
                args.put("reason", proposal.reason());
                return action("需要主管审批，创建审批任务并预占订单", "create_approval_task", args);
            }
            return finish("审批单已创建", "已创建审批单，等待主管审批。");
        }

        String submitObs = lastObservation(pad, "submit_refund");
        long approvedAmount = parseLongOrNull(field(evalObs, "approved_amount_cents")) != null
                ? Long.parseLong(field(evalObs, "approved_amount_cents")) : requestedAmount;
        if (submitObs.isEmpty()) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("order_id", orderId);
            args.put("amount_cents", approvedAmount);
            args.put("reason", proposal.reason());
            return action("PolicyGuard 已放行，提交退款", "submit_refund", args);
        }
        return finishFromSubmit(submitObs, approvedAmount);
    }

    private ReactAction finishFromSubmit(String submitObs, long amountCents) {
        if (submitObs.contains("ok=true")) {
            return finish("退款已提交，生成最终答复",
                    "已提交退款申请：退款金额 " + yuan(amountCents) + " 元，退款单 "
                            + field(submitObs, "refund_id") + "，支付流水 " + field(submitObs, "txn_id")
                            + "，订单状态 " + field(submitObs, "order_status")
                            + "，预计 1-3 个工作日原路退回。");
        }
        return finish("退款提交被拦截",
                "退款提交失败（" + field(submitObs, "rule_code") + "）：" + field(submitObs, "message"));
    }

    private ReactAction action(String thought, String name, Map<String, Object> args) {
        return new ReactAction(thought, name, args, null, new Usage(0, 0), "offline-rule");
    }

    private ReactAction finish(String thought, String answer) {
        return new ReactAction(thought, "finish", Map.of(), answer, new Usage(0, 0), "offline-rule");
    }

    private long resolveRefundAmount(Proposal proposal, String orderObs) {
        if (proposal.amountCents() != null) {
            return proposal.amountCents();
        }
        Long paid = parseLongOrNull(field(orderObs, "paid_amount_cents"));
        Long refunded = parseLongOrNull(field(orderObs, "refunded_amount_cents"));
        if (paid != null && paid > 0) {
            return Math.max(0L, paid - (refunded == null ? 0L : refunded));
        }
        return 0L;
    }

    private String extractTag(String pad, String key) {
        String prefix = key + ": ";
        for (String line : pad.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private String lastObservation(String pad, String tool) {
        String marker = "OBSERVATION[" + tool + "]: ";
        String last = "";
        for (String line : pad.split("\n")) {
            int idx = line.indexOf(marker);
            if (idx >= 0) {
                last = line.substring(idx + marker.length()).trim();
            }
        }
        return last;
    }

    private String field(String observation, String key) {
        if (observation == null || observation.isEmpty()) {
            return "";
        }
        String prefix = key + "=";
        for (String part : observation.split("\\s*\\|\\s*")) {
            if (part.startsWith(prefix)) {
                return part.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private Long parseLongOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static boolean isAddressUpdateMessage(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (containsAnyStatic(text, "改地址", "修改地址", "收货地址", "更改地址", "更新地址", "换地址")) {
            return true;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("shipping address")
                || lower.contains("update address")
                || lower.contains("change address");
    }

    public static String extractAddress(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] markers = {
                "修改为", "变更为", "更新为", "改为", "改成", "换成",
                "地址为", "地址：", "地址:", "到"
        };
        for (String marker : markers) {
            int idx = text.indexOf(marker);
            if (idx >= 0 && idx + marker.length() < text.length()) {
                String candidate = trimAddressPunctuation(text.substring(idx + marker.length()));
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int toIdx = lower.indexOf(" to ");
        if (toIdx >= 0 && toIdx + 4 < text.length()) {
            String candidate = trimAddressPunctuation(text.substring(toIdx + 4));
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return "";
    }

    public static String trimAddressPunctuation(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        int start = 0;
        int end = value.length();
        while (start < end && isLeadingAddressDelimiter(value.charAt(start))) {
            start++;
        }
        while (end > start && isTrailingAddressDelimiter(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end).trim();
    }

    private static boolean isLeadingAddressDelimiter(char ch) {
        return Character.isWhitespace(ch)
                || ch == '：' || ch == ':' || ch == '“' || ch == '"' || ch == '\'' || ch == '，' || ch == ',';
    }

    private static boolean isTrailingAddressDelimiter(char ch) {
        return Character.isWhitespace(ch)
                || ch == '。' || ch == '.' || ch == '！' || ch == '!' || ch == '？' || ch == '?'
                || ch == '”' || ch == '"' || ch == '\'';
    }

    private static boolean containsAnyStatic(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String yuan(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).toPlainString();
    }

    public static Long extractAmountCents(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher yuan = YUAN.matcher(text);
        if (yuan.find()) {
            return parseScaledCents(yuan.group(1), 2);
        }
        Matcher cents = CENTS.matcher(text);
        if (cents.find()) {
            return parseScaledCents(cents.group(1), 0);
        }
        return null;
    }

    private static long parseScaledCents(String raw, int pointShift) {
        BigDecimal scaled = new BigDecimal(raw).movePointRight(pointShift);
        if (scaled.stripTrailingZeros().scale() > 0) {
            return 0L;
        }
        try {
            return scaled.longValueExact();
        } catch (ArithmeticException overflow) {
            return scaled.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
    }

    private String extractReason(String text) {
        String[] parts = text.split("[，,]");
        String candidate = parts.length > 1 ? parts[parts.length - 1].trim() : text.trim();
        return candidate.isEmpty() ? text.trim() : candidate;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
