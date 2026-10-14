"""管理端商户入驻只读场景；提交证据不保存Token、完整手机号或敏感详情值。"""


def exercise(request, database):
    cases = []

    def record(name, method, path, expected=200, token=None, body=None, headers=None):
        value = request(method, path, body=body, token=token, expected=expected, headers=headers)
        entry = {"name": name, "status": expected}
        if isinstance(value, dict):
            entry["code"] = value.get("code")
        cases.append(entry)
        return value

    record("unauthenticated-list", "GET", "/v1/admin/merchant-applications", 401)
    finance = request("POST", "/v1/admin/auth/login", {
        "username": "finance.demo", "password": "Roamly123"
    })["data"]["token"]
    forbidden = record("finance-forbidden", "GET", "/v1/admin/merchant-applications", 403, finance)
    assert forbidden["code"] == "ADMIN_FORBIDDEN"

    reviewer = request("POST", "/v1/admin/auth/login", {
        "username": "reviewer.demo", "password": "Roamly123"
    })["data"]["token"]
    invalid_page = record("invalid-page", "GET", "/v1/admin/merchant-applications?page=0", 400, reviewer)
    assert invalid_page["code"] == "VALIDATION_FAILED"
    invalid_range = record(
        "invalid-submitted-range", "GET",
        "/v1/admin/merchant-applications?submittedFrom=2026-09-05T00:00:00&submittedTo=2026-09-04T00:00:00",
        400, reviewer)
    assert invalid_range["code"] == "INVALID_ARGUMENT"

    listing = record(
        "pending-filter", "GET",
        "/v1/admin/merchant-applications?status=PENDING&cityCode=330100&shopTypeId=1&page=1&size=20",
        token=reviewer)
    page = listing["data"]
    seeded = next(item for item in page["items"] if item["id"] == "9001")
    assert seeded["status"] == "PENDING"
    # 历史申请保留一级类目；只有审核建店时映射到“其他”二级类目。
    assert seeded["shopTypeName"] == "美食"
    assert seeded["cityName"] == "杭州"
    assert seeded["contactPhoneMasked"] == "139****0003"
    cases[-1]["page"] = {
        "page": page["page"], "size": page["size"], "containsSeed": True,
        "maskedPhone": seeded["contactPhoneMasked"], "stringIds": isinstance(seeded["id"], str)
    }

    exact = record(
        "exact-phone-filter", "GET",
        "/v1/admin/merchant-applications?phone=13900000003&page=1&size=20", token=reviewer)
    assert [item["id"] for item in exact["data"]["items"]] == ["9001"]
    cases[-1]["matchedOnlySeed"] = True
    empty = record(
        "empty-page", "GET", "/v1/admin/merchant-applications?status=APPROVED&page=2147483647&size=100",
        token=reviewer)
    assert empty["data"]["items"] == [] and empty["data"]["page"] == 2147483647

    with database.cursor() as cursor:
        cursor.execute(
            "SELECT COUNT(*) FROM operation_audit_log WHERE action='MERCHANT_APPLICATION_SENSITIVE_VIEWED' "
            "AND object_type='MERCHANT_APPLICATION' AND object_id='9001'")
        before = cursor.fetchone()[0]
    detail = record("sensitive-detail", "GET", "/v1/admin/merchant-applications/9001", token=reviewer)
    data = detail["data"]
    assert data["id"] == "9001" and data["status"] == "PENDING" and data["version"] == 1
    assert data["licenseMedia"]["id"] == "8001" and data["licenseMedia"]["purpose"] == "LICENSE"
    assert data["licenseMedia"]["contentPath"].endswith("/9001/media/8001/content")
    assert data["galleryMedia"] == [] and len(data["businessHours"]) == 7
    assert data.get("review") is None and data.get("approvedShopId") is None
    cases[-1]["detail"] = {
        "stringIds": isinstance(data["id"], str) and isinstance(data["licenseMedia"]["id"], str),
        "fullSensitiveFieldsPresent": all(data.get(name) for name in (
            "licenseNumber", "legalRepresentative", "contactName", "contactPhone",
            "settlementAccountName", "settlementBankName", "settlementAccountSuffix")),
        "businessDayCount": len(data["businessHours"]), "licensePurpose": data["licenseMedia"]["purpose"],
        "contentPathOwnedByAdminRoute": True
    }
    with database.cursor() as cursor:
        cursor.execute(
            "SELECT COUNT(*) FROM operation_audit_log WHERE action='MERCHANT_APPLICATION_SENSITIVE_VIEWED' "
            "AND object_type='MERCHANT_APPLICATION' AND object_id='9001'")
        after = cursor.fetchone()[0]
    assert after == before + 1
    cases[-1]["auditAppended"] = True

    missing = record("missing-detail", "GET", "/v1/admin/merchant-applications/999999999", 404, reviewer)
    assert missing["code"] == "MERCHANT_APPLICATION_NOT_FOUND"
    invalid = record("invalid-detail-id", "GET", "/v1/admin/merchant-applications/not-a-number", 400, reviewer)
    assert invalid["code"] == "INVALID_ID"
    return cases
