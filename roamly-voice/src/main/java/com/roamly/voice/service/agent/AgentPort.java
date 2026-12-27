package com.roamly.voice.service.agent;

import com.roamly.voice.service.dialogue.Dialogue.Tools;

import java.util.*;

/** 受限的模型协议。工具参数中只承认候选引用，模型看不到真实业务标识。 */
public interface AgentPort {
    record Call(String id, String name, Map<String, String> args) {}

    record Step(String text, List<Call> calls) {}

    record Message(String role, String text, List<Call> calls, String toolCallId) {
        public static Message text(String role, String content) {
            return new Message(role, content, List.of(), null);
        }
    }

    record Route(long meters, long seconds) {}

    record Weather(String city, String reportTime, String description) {}

    record Point(double longitude, double latitude, String label) {
        public Point {
            if (!Double.isFinite(longitude)
                    || !Double.isFinite(latitude)
                    || Math.abs(longitude) > 180
                    || Math.abs(latitude) > 90) throw new IllegalArgumentException();
        }
    }

    interface Sources extends Tools {
        Point destination(String shopId);
    }

    /** 不同任务按可用能力选择模型。调用方提供本轮剩余的单调时钟截止时间。 */
    Step complete(boolean flash, List<Message> messages, Set<String> tools, long deadline);

    /** 最终答复允许逐块到达；实现不支持流时仍复用完整结果。 */
    default Step summarize(boolean flash, List<Message> messages, long deadline,
            java.util.function.Consumer<String> delta) {
        Step result = complete(flash, messages, Set.of(), deadline);
        delta.accept(result.text());
        return result;
    }

    Weather weather(String cityCode, boolean forecast, long deadline);

    Route route(Point origin, Point destination, boolean driving, long deadline);

    /** 工具白名单和输入说明也是两个仓库共同验证的契约。 */
    Map<String, String> DESCRIPTIONS =
            Map.ofEntries(
                    Map.entry("getWeather", "查询所选城市天气。问天气、降温、下雨时必须调用。"),
                    Map.entry("readPreferences", "读取本人偏好，仅作软排序。"),
                    Map.entry("searchShops", "找本城门店，关键词 keyword 可省略。不要凭空指定店名。"),
                    Map.entry("listProducts", "按上一步门店引用 ref 查在售套餐。省略 ref 时按当前条件检索多家。"),
                    Map.entry("readReviews", "查询第 ref 家门店的最近点评样本。"),
                    Map.entry("readPosts", "查询第 ref 家门店的探店笔记样本。"),
                    Map.entry("compareProducts", "比较当前展示的套餐价格与适用条件。"),
                    Map.entry("planRoute", "查询用户选择起点到第 ref 个已展示候选的路线，未指定可省略序号。用户问距离、步行或驾车时间时调用。"),
                    Map.entry("nextPage", "查询下一批候选，避免与上轮重复。"),
                    Map.entry("listMyVouchers", "仅本轮已请求的本人券详情，不能抵扣新订单。"),
                    Map.entry("listMyOrders", "仅本轮请求的本人订单摘要。"),
                    Map.entry("previewPurchase", "仅用户明确购买时请求预览，不提交。"),
                    Map.entry("previewCancel", "仅用户明确取消待付款订单时请求预览，不提交。"));
}
