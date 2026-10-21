package com.plant.eam.asset.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-546/547：来源拥有方核真实业务动作授权；禁止仅照抄请求或自行声明可信身份。 */
public interface EquipmentBusinessSourceProvider {
    String docType();

    /** 必须核验真实来源单据、设备关系及动作实例；后台同时核实际服务端任务/事件上下文。 */
    Authorization verify(Request request);

    enum WriteKind {
        USE_STATUS,
        TECH_STATUS,
        EVENT,
        INSTALLATION,
        SCRAP
    }

    record Request(
            String docType,
            UUID docId,
            UUID actionInstanceId,
            UUID equipmentId,
            WriteKind kind,
            JsonNode payload) {
        public Request {
            payload = payload == null ? null : payload.deepCopy();
        }

        @Override
        public JsonNode payload() {
            return payload == null ? null : payload.deepCopy();
        }
    }

    /** executionId只能来自真实后台执行实例，不能由请求自报；在线调用可为空。 */
    record Authorization(
            Request request, UUID actorId, String operatorName, String docNo, UUID executionId) {}
}
