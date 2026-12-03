package com.diagramio.e2e;

import static com.diagramio.e2e.E2eTestBase.JSON;
import static com.diagramio.e2e.E2eTestBase.obj;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class GzipDiagramFixture {

    private static final String[] ENTITIES = {
            "Khách hàng", "Đơn hàng", "Sản phẩm", "Kho hàng", "Hóa đơn", "Thanh toán", "Giao nhận", "Phiếu nhập"
    };

    private GzipDiagramFixture() {
    }

    static ObjectNode largeDiagramData() {
        return diagramData(380);
    }

    static ObjectNode diagramData(int nodeCount) {
        ObjectNode data = JSON.createObjectNode();
        ArrayNode nodes = data.putArray("nodes");
        ArrayNode edges = data.putArray("edges");
        for (int i = 0; i < nodeCount; i++) {
            String entity = ENTITIES[i % ENTITIES.length];
            ObjectNode node = obj("id", "class-" + i, "type", "umlClass", "label", entity + " «thực thể» #" + i,
                    "position", obj("x", (i % 12) * 240, "y", (i / 12) * 160),
                    "note", "Mô-đun " + entity + " — dữ liệu «kiểm thử» & nhóm \"A/B\" ☕");
            node.putArray("attributes")
                    .add(obj("name", "mã định danh", "type", "UUID", "visibility", "private"))
                    .add(obj("name", "trạng thái", "type", "String", "visibility", "private"))
                    .add(obj("name", "ngày cập nhật", "type", "Instant", "visibility", "protected"));
            nodes.add(node);

            if (i > 0) {
                boolean association = i % 3 == 0;
                edges.add(obj("id", "relation-" + i, "source", "class-" + ((i - 1) / 2), "target", "class-" + i,
                        "type", association ? "association" : "dependency",
                        "label", association ? "quản lý" : "sử dụng", "multiplicity", "1..*"));
            }
        }
        return data;
    }
}
