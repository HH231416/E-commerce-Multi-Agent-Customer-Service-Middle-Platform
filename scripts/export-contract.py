"""从 Java Controller 导出已实现路由，避免接口文档列入不存在的端点。"""
from pathlib import Path
import re
import json

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "backend/src/main/java"
SCHEMAS = {
    "ProductInput": {"name": "string", "description": "string", "categoryId": "string", "skus": "array"},
    "CategoryInput": {"name": "string"},
    "StatusInput": {"status": "string", "version": "integer"},
    "SkuUpdate": {"priceMinor": "integer", "status": "string", "version": "integer"},
    "StockInput": {"delta": "integer", "requestKey": "string"},
    "CartInput": {"skuId": "string", "quantity": "integer"},
    "OrderInput": {"quoteId": "string", "requestKey": "string"},
    "ShipInput": {"carrier": "string", "trackingNo": "string", "requestKey": "string"},
    "PolicyInput": {"shippingMinor": "integer", "freeShippingThreshold": "integer", "discountThreshold": "integer", "discountMinor": "integer", "version": "integer"},
    "AddressService.Input": {"recipient": "string", "phone": "string", "region": "string", "street": "string"},
    "CheckoutService.Input": {"addressId": "string", "items": "array"},
    "Login": {"username": "string", "password": "string"},
    "SwitchShop": {"shopId": "string"},
    "Create": {"title": "string"},
    "Send": {"content": "string", "clientMessageKey": "string"},
    "Reason": {"reason": "string"},
    "Reply": {"content": "string"},
    "Mode": {"target": "string", "nextStaffId": "string"},
    "Transition": {"target": "string", "content": "string", "internal": "boolean"},
    "Draft": {"conversationId": "string", "orderId": "string", "reason": "string", "requestKey": "string", "operation": "string", "items": "array"},
    "Shipment": {"carrier": "string", "trackingNo": "string"},
    "Confirm": {"version": "integer", "idempotencyKey": "string"},
    "Review": {"approved": "boolean", "note": "string"},
    "Document": {"title": "string", "content": "string", "visibility": "string", "effectiveFrom": "integer", "effectiveTo": "integer"},
    "Status": {"status": "string"},
    "Activate": {"expectedVersion": "integer"},
    "Query": {"query": "string"},
    "Candidate": {"title": "string", "content": "string"},
    "Feedback": {"helpful": "boolean", "note": "string"},
    "StaffUpdate": {"capacity": "integer", "enabled": "boolean"},
}

SCHEMAS["CatalogService.ProductInput"] = SCHEMAS["ProductInput"]
SCHEMAS["CheckoutService.PolicyInput"] = SCHEMAS["PolicyInput"]


def export():
    paths = {}
    for source in sorted(SOURCE.rglob("*.java")):
        text = source.read_text(encoding="utf-8")
        if "@RestController" not in text:
            continue
        prefix = re.search(r'@RequestMapping\("([^"]+)"\)', text)
        if not prefix:
            continue
        # 方法参数可能有多行；取得路由注解到方法体之间的完整声明。
        pattern = r'@(Get|Post|Delete)Mapping(?:\((.*?)\))?\s*(?:@Transactional\s*)?(?:public\s+)?[^\n{]+(?:\n[^\n{]+)*?\{'
        for match in re.finditer(pattern, text, re.S):
            method = match.group(1).lower()
            options = match.group(2) or ""
            suffix = re.search(r'"([^"]*)"', options)
            path = prefix.group(1) + (suffix.group(1) if suffix else "")
            signature = match.group(0)
            operation = {
                "operationId": source.stem + "_" + method + "_" + re.sub(r"[^a-zA-Z0-9]+", "_", path).strip("_"),
                "tags": [source.parent.name],
                "responses": {
                    "200": {"description": "成功。返回当前主体授权范围内的 JSON 数据；事件接口返回 SSE。"},
                    "400": {"description": "参数无效"},
                    "401": {"description": "未登录或会话失效"},
                    "403": {"description": "权限不足或 CSRF 校验失败"},
                    "404": {"description": "资源不存在或无权访问"},
                    "409": {"description": "状态、版本或幂等内容冲突"},
                    "429": {"description": "调用、连接或预算限制"},
                    "503": {"description": "依赖或未验收的连接器不可用"},
                },
            }
            operation["parameters"] = [
                {"name": name, "in": "path", "required": True, "schema": {"type": "string"}}
                for name in re.findall(r"\{([^}]+)\}", path)
            ]
            if path.endswith("/events"):
                operation["parameters"].append({"name": "after", "in": "query", "required": False, "schema": {"type": "integer", "minimum": 0, "default": 0}})
                operation["responses"]["200"]["content"] = {"text/event-stream": {"schema": {"type": "string"}}}
            if method in {"post", "delete"}:
                operation["security"] = [{"sessionCookie": [], "csrfHeader": []}]
                body = re.search(r"@RequestBody\s+([\w.]+)", signature)
                if body and body.group(1) in SCHEMAS:
                    fields = SCHEMAS[body.group(1)]
                    if source.stem == "AuthController" and body.group(1) == "Login":
                        fields = SCHEMAS["Login"]
                    if source.stem == "QualityController" and body.group(1) == "Review":
                        fields = {"status": "string", "note": "string"}
                    if source.stem == "AccountController" and body.group(1) == "Create":
                        fields = {"username": "string", "password": "string", "displayName": "string", "role": "string"}
                    if source.stem == "QualityController" and body.group(1) == "Reply":
                        fields = {"title": "string", "content": "string"}
                    operation["requestBody"] = {"required": True, "content": {"application/json": {"schema": {"type": "object", "properties": {key: {"type": kind} for key, kind in fields.items()}}}}}
                    if body.group(1) == "Draft":
                        operation["requestBody"]["content"]["application/json"]["schema"]["properties"]["items"]["items"] = {"type": "object", "required": ["itemId", "quantity"], "properties": {"itemId": {"type": "string"}, "quantity": {"type": "integer", "minimum": 1}}}
                    if body.group(1) == "CheckoutService.Input":
                        operation["requestBody"]["content"]["application/json"]["schema"]["properties"]["items"]["items"] = {"type": "object", "required": ["skuId", "quantity"], "properties": {"skuId": {"type": "string"}, "quantity": {"type": "integer", "minimum": 1, "maximum": 99}}}
                    if body.group(1).endswith("ProductInput"):
                        operation["requestBody"]["content"]["application/json"]["schema"]["properties"]["skus"]["items"] = {"type": "object", "required": ["code", "specifications", "priceMinor", "stock"], "properties": {"code": {"type": "string"}, "specifications": {"type": "string"}, "priceMinor": {"type": "integer", "minimum": 1}, "stock": {"type": "integer", "minimum": 0}}}
                    if source.stem == "MallController":
                        operation["requestBody"]["content"]["application/json"]["schema"]["required"] = [k for k in fields if k != "categoryId"]
                if "MultipartFile" in signature:
                    operation["requestBody"] = {"required": True, "content": {"multipart/form-data": {"schema": {"type": "object", "required": ["file"], "properties": {"file": {"type": "string", "format": "binary"}}}}}}
            if path in {"/api/v1/health", "/api/v1/auth/csrf"}:
                operation["security"] = []
            if path.endswith("/integrations/callback"):
                operation["security"] = [{"callbackSignature": []}]
                callback_fields = ["eventId", "commandId", "status", "amountMinor", "externalId", "occurredAt"]
                callback_schema = {"type": "object", "required": callback_fields, "properties": {key: {"type": "integer" if key in {"amountMinor", "occurredAt"} else "string"} for key in callback_fields}}
                operation["requestBody"] = {"required": True, "content": {"application/json": {"schema": callback_schema}}}
            if path.endswith("/mall/payments/callback"):
                operation["security"] = [{"paymentSignature": []}]
                operation["parameters"].append({"name": "X-Payment-Timestamp", "in": "header", "required": True, "schema": {"type": "string"}, "description": "Unix毫秒，允许五分钟偏差；HMAC-SHA256(timestamp + '.' + 原始JSON请求体)"})
                fields = {"eventId": "string", "merchantId": "string", "paymentId": "string", "amountMinor": "integer", "currency": "string", "status": "string", "providerId": "string"}
                operation["requestBody"] = {"required": True, "content": {"application/json": {"schema": {"type": "object", "required": list(fields), "properties": {k: {"type": v} for k, v in fields.items()}}}}}
            paths.setdefault(path, {})[method] = operation
    spec = {
        "openapi": "3.0.3",
        "info": {"title": "电商多智能体客服中台", "version": "2.0.0", "description": "已实现路由清单。使用 HttpOnly 会话 Cookie；POST 必须携带 /auth/csrf 返回的 X-CSRF-TOKEN。交易回调使用原始请求体 HMAC-SHA256 签名。金额单位为分，时间单位为 Unix 毫秒。"},
        "servers": [{"url": "http://localhost:8080"}],
        "security": [{"sessionCookie": []}],
        "paths": paths,
        "components": {"securitySchemes": {
            "sessionCookie": {"type": "apiKey", "in": "cookie", "name": "SUPPORT_SESSION"},
            "csrfHeader": {"type": "apiKey", "in": "header", "name": "X-CSRF-TOKEN"},
            "callbackSignature": {"type": "apiKey", "in": "header", "name": "X-Callback-Signature"},
            "paymentSignature": {"type": "apiKey", "in": "header", "name": "X-Payment-Signature"},
        }},
    }
    target = ROOT / "contracts/openapi.yaml"
    target.parent.mkdir(exist_ok=True)
    # JSON 是合法 YAML 1.2，避免生成契约额外依赖。
    target.write_text(json.dumps(spec, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"导出 {sum(len(value) for value in paths.values())} 个接口：{target}")


if __name__ == "__main__":
    export()
