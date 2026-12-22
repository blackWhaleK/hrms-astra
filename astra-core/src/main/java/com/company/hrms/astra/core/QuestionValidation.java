package com.company.hrms.astra.core;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** 校验提问与冻结选项的对应关系，避免无效问题挂起或越界选项进入模型。 */
final class QuestionValidation {
    private static final int MAX_QUESTIONS = 4;
    private static final int MAX_OPTIONS = 6;
    private static final int MAX_ANSWER_CHARS = 4096;

    private QuestionValidation() {}

    static void checkQuestions(JsonNode questions) {
        SpiChecks.require(questions.isArray() && !questions.isEmpty() && questions.size() <= MAX_QUESTIONS, "questions");
        var ids = new HashSet<String>();
        for (var question : questions) {
            SpiChecks.require(text(question.path("id")) && ids.add(question.get("id").textValue())
                    && text(question.path("question")), "question");
            var options = question.path("options");
            SpiChecks.require(options.isArray() && options.size() >= 2 && options.size() <= MAX_OPTIONS, "options");
            var seen = new HashSet<String>();
            for (var option : options) {
                SpiChecks.require(text(option) && seen.add(option.textValue()), "option");
            }
        }
    }

    static void checkAnswer(JsonNode questions, JsonNode response) {
        SpiChecks.require(response.isObject() && response.size() == 1
                && response.toString().length() <= MAX_ANSWER_CHARS, "response");
        if (response.has("freeText")) {
            SpiChecks.require(text(response.get("freeText")), "freeText");
            return;
        }
        var answers = response.path("answers");
        SpiChecks.require(answers.isArray() && answers.size() == questions.size(), "answers");
        var remaining = new HashMap<String, JsonNode>();
        questions.forEach(q -> remaining.put(q.path("id").textValue(), q));
        for (var answer : answers) {
            var question = remaining.remove(answer.path("id").textValue());
            SpiChecks.require(question != null, "id");
            checkSelection(question, answer);
        }
    }

    private static void checkSelection(JsonNode question, JsonNode answer) {
        answer.fieldNames().forEachRemaining(key ->
                SpiChecks.require(Set.of("id", "selected", "customText").contains(key), "answer"));
        var selected = answer.path("selected");
        boolean custom = answer.has("customText");
        SpiChecks.require(!custom || question.path("allowCustom").asBoolean() && text(answer.get("customText")), "customText");
        int count = selected.size() + (custom ? 1 : 0);
        SpiChecks.require((selected.isArray() || selected.isMissingNode()) && count > 0
                && (count == 1 || question.path("multiSelect").asBoolean()), "selected");
        var options = new HashSet<JsonNode>();
        question.path("options").forEach(options::add);
        for (var selection : selected) {
            SpiChecks.require(options.remove(selection), "selected");
        }
    }

    private static boolean text(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank();
    }
}
