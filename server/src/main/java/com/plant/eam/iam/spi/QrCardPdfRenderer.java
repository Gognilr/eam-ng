package com.plant.eam.iam.spi;

/** 一次性渲染 IAM 个人二维码卡片的结构化端口。 */
public interface QrCardPdfRenderer {
    byte[] render(QrCard card);

    record QrCard(String payload, String name, String employeeNo) {}
}
