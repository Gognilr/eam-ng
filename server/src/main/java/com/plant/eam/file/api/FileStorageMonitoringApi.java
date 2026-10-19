package com.plant.eam.file.api;

import java.util.List;

/** 文件模块拥有的当前容量采样；不接受调用方路径，不返回目录或异常正文。 */
/** 文件模块拥有的本次容量采样；不接受外部路径、身份或客户端容量值。 */
public interface FileStorageMonitoringApi {
    List<FileStorageCapacitySample> sampleCapacity();
}
