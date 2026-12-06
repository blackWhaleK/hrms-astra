package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;

final class Es7Vectors {
    private Es7Vectors() {
    }

    static void validate(float[] vector, int dimensions) {
        SpiChecks.require(vector != null && vector.length == dimensions, "embedding.dimensions");
        double squaredNorm = 0;
        for (float coordinate : vector) {
            SpiChecks.require(Float.isFinite(coordinate), "embedding.coordinate");
            squaredNorm += (double) coordinate * coordinate;
        }
        // ES7 将文档向量模长保存为 float，校验该精度下的模长可避免余弦计算除零或溢出。
        float norm = (float) Math.sqrt(squaredNorm);
        SpiChecks.require(Float.isFinite(norm) && norm > 0, "embedding.norm");
    }
}
