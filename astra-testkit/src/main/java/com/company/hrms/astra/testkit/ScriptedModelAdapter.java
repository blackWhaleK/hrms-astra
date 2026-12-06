package com.company.hrms.astra.testkit;

import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.Function;

/** 可重复的模型替身，记录每步真实请求并按剧本返回结构化响应。 */
public final class ScriptedModelAdapter implements ModelAdapter {
    private final Queue<Function<ModelRequest, ModelResponse>> steps = new ArrayDeque<>();
    private final List<ModelRequest> requests = new ArrayList<>();

    public synchronized void then(Function<ModelRequest, ModelResponse> step) {
        steps.add(step);
    }

    public void then(ModelResponse response) {
        then(request -> response);
    }

    public synchronized List<ModelRequest> requests() {
        return List.copyOf(requests);
    }

    @Override
    public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
        Function<ModelRequest, ModelResponse> step;
        synchronized (this) {
            requests.add(request);
            step = steps.poll();
        }
        if (step == null) {
            throw new AssertionError("没有为本次推理配置剧本");
        }
        var result = step.apply(request);
        if (request.streamingEnabled() && !result.message().text().isEmpty()) {
            onTextDelta.accept(result.message().text());
        }
        return result;
    }
}
