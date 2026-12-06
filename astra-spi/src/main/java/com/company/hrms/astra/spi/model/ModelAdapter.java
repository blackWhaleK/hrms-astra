package com.company.hrms.astra.spi.model;

import java.util.function.Consumer;

/**
 * 一次模型推理的适配边界。实现者只接收工具 Schema，并把模型提出的调用交回运行时。
 * 流式启用时回调仅接收正文增量，完整正文、调用提议和用量由返回值提供。
 */
@FunctionalInterface
public interface ModelAdapter {

    ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta);
}
