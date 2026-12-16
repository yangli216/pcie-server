package com.regionalai.modelab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

enum Sample {
    QA("qa", "问答", "根据以下内部规则，用两句话回答员工的问题。规则：测试电脑可借 7 天，期满前可续借一次，续借 3 天。请给出最长可借天数和续借条件。",
        "测试电脑最长可以借 10 天。需要在原来的 7 天到期前申请续借，且只能续借一次。"),
    LONG("long", "长文本", longPrompt(), longAnswer()),
    JSON("json", "固定 JSON", "从合成记录“设备 A-17，借用 3 天，已归还”提取信息。只输出一个 JSON 对象，字段必须为 deviceId（字符串）、days（整数）和 returned（布尔值）。请勿使用 Markdown 代码围栏或额外字段。",
        "{\"deviceId\":\"A-17\",\"days\":3,\"returned\":true}");

    static final double TEMPERATURE = 0.2;
    static final int MAX_TOKENS = 2200;
    private static final String SYSTEM = "你是文档助手。依据输入完成任务，保留原文事实。";

    final String id;
    final String label;
    final String prompt;
    final String demoOutput;

    Sample(String id, String label, String prompt, String demoOutput) {
        this.id = id;
        this.label = label;
        this.prompt = prompt;
        this.demoOutput = demoOutput;
    }

    static Sample find(String id) {
        for (Sample sample : values()) {
            if (sample.id.equals(id)) return sample;
        }
        return null;
    }

    ArrayNode messages() {
        ArrayNode messages = ModelAb.JSON.createArrayNode();
        messages.addObject().put("role", "system").put("content", SYSTEM);
        messages.addObject().put("role", "user").put("content", prompt);
        return messages;
    }

    ObjectNode payload(String model, boolean stream) {
        ObjectNode body = ModelAb.JSON.createObjectNode();
        body.put("model", model);
        body.set("messages", messages());
        body.put("stream", stream);
        body.put("temperature", TEMPERATURE);
        body.put("max_tokens", MAX_TOKENS);
        return body;
    }

    String checkJson(String output) {
        try {
            JsonNode value = ModelAb.JSON.readTree(output);
            if (value == null || !value.isObject()) return "需要返回一个 JSON 对象";
            if (value.size() != 3 || !"A-17".equals(value.path("deviceId").asText())
                || !value.path("days").isIntegralNumber() || !value.path("days").canConvertToInt()
                || value.path("days").intValue() != 3
                || !value.path("returned").isBoolean() || !value.path("returned").booleanValue()) {
                return "字段、类型或预期值不匹配";
            }
            return "";
        } catch (JsonProcessingException e) {
            return "回答无法直接解析为 JSON";
        }
    }

    private static String longPrompt() {
        StringBuilder prompt = new StringBuilder("根据以下虚构项目记录，撰写约 1,200 字的交付复盘。");
        prompt.append("按目标、过程、风险、改进四节展开，保留关键数字，不添加记录之外的事实。\n\n");
        for (int day = 1; day <= 18; day++) {
            prompt.append("第 ").append(day).append(" 天。计划验收 ").append(10 + day)
                .append(" 件测试设备，已验收 ").append(8 + day)
                .append(" 件，2 件因标签不一致暂缓。值班人员核对入库编号，交接时记录待办及负责人。\n");
        }
        return prompt.toString();
    }

    private static String longAnswer() {
        StringBuilder answer = new StringBuilder("一、目标\n项目连续 18 天验收测试设备。每天以编号、标签和交接记录作为验收依据。\n\n二、过程\n");
        for (int day = 1; day <= 18; day++) {
            answer.append("第 ").append(day).append(" 天计划验收 ").append(10 + day).append(" 件设备，完成 ")
                .append(8 + day).append(" 件。剩余 2 件因标签不一致暂缓，值班人员在交接记录中保留待办和负责人。\n");
        }
        return answer.append("\n三、风险\n标签不一致会影响入库记录与设备的对应关系。\n\n四、改进\n在验收前统一检查标签，并持续核对交接待办。").toString();
    }
}
