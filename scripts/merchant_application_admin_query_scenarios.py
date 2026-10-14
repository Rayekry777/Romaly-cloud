"""管理端商户入驻只读场景；提交证据不保存Token、完整手机号或敏感详情值。"""


def exercise(request, database, audit_database=None, application_id="9001", phone="13900000003",
             license_media_id="8001", shop_type_id="1", city_code="330100",
             expected_shop_type_name="美食", expected_city_name="杭州",
             expected_version=1, expected_gallery_count=0,
             finance_username="finance.demo", reviewer_username="reviewer.demo",
             admin_password="Roamly123", evidence_masked_phone=None,
             request_content=None, other_application_id="9002", expected_license_bytes=543):
    cases = []
    audit_database = audit_database or database

    def record(name, method, path, expected=200, token=None, body=None, headers=None):
        value = request(method, path, body=body, token=token, expected=expected, headers=headers)
        entry = {"name": name, "status": expected}
        if isinstance(value, dict):
            entry["code"] = value.get("code")
        cases.append(entry)
        return value

    record("unauthenticated-list", "GET", "/v1/admin/merchant-applications", 401)
    finance = request("POST", "/v1/admin/auth/login", {
        "username": finance_username, "password": admin_password
    })["data"]["token"]
    forbidden = record("finance-forbidden", "GET", "/v1/admin/merchant-applications", 403, finance)
    assert forbidden["code"] == "ADMIN_FORBIDDEN"

    reviewer = request("POST", "/v1/admin/auth/login", {
        "username": reviewer_username, "password": admin_password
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
        f"/v1/admin/merchant-applications?status=PENDING&cityCode={city_code}&shopTypeId={shop_type_id}&page=1&size=20",
        token=reviewer)
    page = listing["data"]
    seeded = next(item for item in page["items"] if item["id"] == application_id)
    assert seeded["status"] == "PENDING"
    # 历史申请保留一级类目；只有审核建店时映射到“其他”二级类目。
    assert seeded["shopTypeName"] == expected_shop_type_name
    assert seeded["cityName"] == expected_city_name
    expected_mask = phone[:3] + "****" + phone[-4:] if len(phone) >= 7 else "***"
    assert seeded["contactPhoneMasked"] == expected_mask
    cases[-1]["page"] = {
        "page": page["page"], "size": page["size"], "containsSeed": True,
        "maskedPhone": evidence_masked_phone or seeded["contactPhoneMasked"],
        "stringIds": isinstance(seeded["id"], str)
    }

    exact = record(
        "exact-phone-filter", "GET",
        f"/v1/admin/merchant-applications?phone={phone}&page=1&size=20", token=reviewer)
    assert [item["id"] for item in exact["data"]["items"]] == [application_id]
    cases[-1]["matchedOnlySeed"] = True
    empty = record(
        "empty-page", "GET", "/v1/admin/merchant-applications?status=APPROVED&page=2147483647&size=100",
        token=reviewer)
    assert empty["data"]["items"] == [] and empty["data"]["page"] == 2147483647

    with audit_database.cursor() as cursor:
        cursor.execute(
            "SELECT COUNT(*) FROM operation_audit_log WHERE action='MERCHANT_APPLICATION_SENSITIVE_VIEWED' "
            "AND object_type='MERCHANT_APPLICATION' AND object_id=%s", (application_id,))
        before = cursor.fetchone()[0]
    detail = record("sensitive-detail", "GET", f"/v1/admin/merchant-applications/{application_id}", token=reviewer)
    data = detail["data"]
    assert data["id"] == application_id and data["status"] == "PENDING" and data["version"] == expected_version
    assert data["licenseMedia"]["id"] == license_media_id and data["licenseMedia"]["purpose"] == "LICENSE"
    assert data["licenseMedia"]["contentPath"].endswith(f"/{application_id}/media/{license_media_id}/content")
    assert len(data["galleryMedia"]) == expected_gallery_count and len(data["businessHours"]) == 7
    assert data.get("review") is None and data.get("approvedShopId") is None
    cases[-1]["detail"] = {
        "stringIds": isinstance(data["id"], str) and isinstance(data["licenseMedia"]["id"], str),
        "fullSensitiveFieldsPresent": all(data.get(name) for name in (
            "licenseNumber", "legalRepresentative", "contactName", "contactPhone",
            "settlementAccountName", "settlementBankName", "settlementAccountSuffix")),
        "businessDayCount": len(data["businessHours"]), "licensePurpose": data["licenseMedia"]["purpose"],
        "contentPathOwnedByAdminRoute": True
    }
    with audit_database.cursor() as cursor:
        cursor.execute(
            "SELECT COUNT(*) FROM operation_audit_log WHERE action='MERCHANT_APPLICATION_SENSITIVE_VIEWED' "
            "AND object_type='MERCHANT_APPLICATION' AND object_id=%s", (application_id,))
        after = cursor.fetchone()[0]
    assert after == before + 1
    cases[-1]["auditAppended"] = True

    missing = record("missing-detail", "GET", "/v1/admin/merchant-applications/999999999", 404, reviewer)
    assert missing["code"] == "MERCHANT_APPLICATION_NOT_FOUND"
    invalid = record("invalid-detail-id", "GET", "/v1/admin/merchant-applications/not-a-number", 400, reviewer)
    assert invalid["code"] == "INVALID_ID"

    if request_content is not None:
        def media(name, path, expected=200, token=None):
            value, response_headers = request_content("GET", path, token=token, expected=expected)
            entry = {"name": name, "status": expected}
            if isinstance(value, dict):
                entry["code"] = value.get("code")
            cases.append(entry)
            return value, response_headers

        path = f"/v1/admin/merchant-applications/{application_id}/media/{license_media_id}/content"
        value, _ = media("media-unauthenticated", path, 401)
        assert value["code"] == "UNAUTHORIZED"
        value, _ = media("media-finance-forbidden", path, 403, finance)
        assert value["code"] == "ADMIN_FORBIDDEN"
        value, _ = media("media-invalid-application-id",
                         f"/v1/admin/merchant-applications/invalid/media/{license_media_id}/content",
                         400, reviewer)
        assert value["code"] == "INVALID_ID"
        value, _ = media("media-invalid-id",
                         f"/v1/admin/merchant-applications/{application_id}/media/invalid/content",
                         400, reviewer)
        assert value["code"] == "INVALID_ID"
        value, _ = media("media-missing-application",
                         f"/v1/admin/merchant-applications/9223372036854775807/media/{license_media_id}/content",
                         404, reviewer)
        assert value["code"] == "MERCHANT_APPLICATION_NOT_FOUND"
        value, _ = media("media-wrong-application",
                         f"/v1/admin/merchant-applications/{other_application_id}/media/{license_media_id}/content",
                         404, reviewer)
        assert value["code"] == "BUSINESS_MEDIA_NOT_FOUND"
        content, response_headers = media("media-content", path, token=reviewer)
        assert isinstance(content, bytes) and len(content) == expected_license_bytes
        assert response_headers.get("content-type", "").startswith("image/")
        assert response_headers.get("content-length") == str(expected_license_bytes)
        assert "max-age=300" in response_headers.get("cache-control", "")
        assert "private" in response_headers.get("cache-control", "")
        assert "inline" in response_headers.get("content-disposition", "")
        cases[-1]["response"] = {
            "bytesMatchMetadata": True, "imageContentType": True,
            "contentLengthHeader": True, "privateCache": True, "inlineDisposition": True
        }
    return cases
