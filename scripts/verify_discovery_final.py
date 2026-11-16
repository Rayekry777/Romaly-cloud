"""Final single-VM acceptance gate for the public Discovery slice.

The verifier exercises the already deployed Gateway/Product/Trade/Discovery
runtime.  It creates only invocation-owned database fixtures, uses exact-key
cleanup, never replaces containers or environment files, and retains committed
Discovery Inbox rows as replay guards.  Evidence contains no credentials,
tokens, raw response bodies, or arbitrary remote command output.
"""
from __future__ import annotations

import argparse
from contextlib import ExitStack
from datetime import datetime, timezone
import hashlib
import json
import math
from pathlib import Path
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

import pymysql

import deploy_discovery_product_events as shared
from remote import HOST, REMOTE_ROOT, connect
from vm_tunnel import forward


ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / "docs/verification/discovery-final.json"
GATEWAY = f"http://{HOST}:18080/api"
PASSWORD_HASH = "$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO"
SERVICES = ("product", "trade", "discovery")
CONTAINERS = {name: f"roamly-cloud-{name}-1" for name in SERVICES}
SORTS = ("RECOMMENDED", "DISTANCE", "SALES", "SCORE")
SAFE_TRIGGER = re.compile(r"verify_discovery_(?:rollback|unknown)_[0-9]{8}")


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True)
    options = parser.parse_args(argv)
    if options.confirm_target != HOST:
        parser.error("--confirm-target must be the authorized test VM")
    return options


def percentile_nearest_rank(samples, percentile):
    """Return a deterministic nearest-rank percentile in milliseconds."""
    if not samples or not 0 < percentile <= 100:
        raise ValueError("samples and percentile are required")
    ordered = sorted(float(value) for value in samples)
    return ordered[max(0, math.ceil(percentile / 100 * len(ordered)) - 1)]


def seata_terminal_outcome(status):
    """Map only explicit TC terminal states; Finished deliberately stays held."""
    normalized = (status or "").strip().lower()
    if normalized == "committed":
        return "COMMITTED"
    if normalized in {"rollbacked", "timeoutrollbacked"}:
        return "ROLLED_BACK"
    return "UNKNOWN"


def reserve_key(user_id, key):
    return "order-reserve:" + hashlib.sha256(f"{user_id}|{key}".encode()).hexdigest()


def safe_failure(error):
    """Return only a bounded failure type for committed evidence."""
    return {"failureType": type(error).__name__}


def request_json(method, path, expected=200, body=None, token=None, key=None,
                 timeout=35):
    headers = {"Accept": "application/json"}
    payload = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        payload = json.dumps(body).encode()
    if token:
        headers["Authorization"] = "Bearer " + token
    if key:
        headers["Idempotency-Key"] = key
    call = urllib.request.Request(GATEWAY + path, data=payload, headers=headers,
                                  method=method)
    started = time.perf_counter()
    try:
        response = urllib.request.urlopen(call, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        elapsed = (time.perf_counter() - started) * 1000
        if response.status != expected:
            code = None
            try:
                code = json.loads(raw).get("code")
            except (json.JSONDecodeError, AttributeError):
                pass
            raise AssertionError(
                f"{method} {path}: expected {expected}, got {response.status}, code={code}")
        value = json.loads(raw) if raw else None
        return value, elapsed


def wait_for(description, supplier, predicate=lambda value: bool(value), timeout=120):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        last = supplier()
        if predicate(last):
            return last
        time.sleep(1)
    raise AssertionError(description + " (last state did not satisfy the gate)")


def one(database, sql, args=()):
    with database.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchone()


def rows(database, sql, args=()):
    with database.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchall()


def trigger_sql(name, table, condition, message):
    """Build a single exact, invocation-owned MySQL failure trigger."""
    if not SAFE_TRIGGER.fullmatch(name) or table not in {"voucher_order", "event_outbox"}:
        raise ValueError("unsafe verification trigger identity")
    if not re.fullmatch(r"[A-Za-z0-9_=' .-]+", condition):
        raise ValueError("unsafe verification trigger predicate")
    return (f"CREATE TRIGGER `{name}` BEFORE "
            + ("INSERT" if table == "voucher_order" else "UPDATE")
            + f" ON `{table}` FOR EACH ROW BEGIN IF {condition} THEN "
              f"SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='{message}'; END IF; END")


def published_ports(ssh):
    output = shared.quiet(ssh,
        "docker ps --filter label=com.docker.compose.project=roamly-cloud "
        "--format '{{.Names}}|{{.Ports}}'")
    return shared.require_gateway_only(output)


def runtime_snapshot(ssh):
    result = {}
    for name, container in CONTAINERS.items():
        state = shared.container_state(ssh, container)
        if state["health"] != "healthy" or not state["readOnlyRoot"] or state["portBindings"]:
            raise RuntimeError(name + " runtime is not healthy and isolated")
        container_id = shared.quiet(ssh,
            "docker inspect --format '{{.Id}}' " + container)
        if not re.fullmatch(r"[a-f0-9]{64}", container_id):
            raise RuntimeError(name + " container identity has an invalid shape")
        result[name] = {"imageId": state["image"], "containerId": container_id}
    return result


def read_env(ssh, relative):
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/" + relative) as stream:
        return dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                    if "=" in line and not line.startswith("#"))


def database_connections(ssh, stack):
    core = read_env(ssh, "core/.env")
    port = stack.enter_context(forward(
        ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306))
    common = {"host": "127.0.0.1", "port": port, "autocommit": True,
              "charset": "utf8mb4"}
    mappings = {
        "root": ("root", core["MYSQL_ROOT_PASSWORD"], None),
        "identity": ("roamly_identity", core["IDENTITY_DB_PASSWORD"], "roamly_identity"),
        "merchant": ("roamly_merchant", core["MERCHANT_DB_PASSWORD"], "roamly_merchant"),
        "product": ("roamly_product", core["PRODUCT_DB_PASSWORD"], "roamly_product"),
        "trade": ("roamly_trade", core["TRADE_DB_PASSWORD"], "roamly_trade"),
        "discovery": ("roamly_discovery", core["DISCOVERY_DB_PASSWORD"], "roamly_discovery"),
    }
    result = {}
    for name, (user, password, database) in mappings.items():
        result[name] = pymysql.connect(**common, user=user, password=password,
                                       database=database)
        stack.callback(result[name].close)
    return result


def authoritative_reference(merchant):
    district = one(merchant, "SELECT d.code,d.center_longitude,d.center_latitude,d.city_code "
        "FROM district d JOIN city c ON c.code=d.city_code AND c.status=1 "
        "WHERE d.status=1 AND d.center_longitude IS NOT NULL AND d.center_latitude IS NOT NULL "
        "AND d.service_radius_km>0 ORDER BY d.sort,d.id LIMIT 1")
    categories = rows(merchant, "SELECT root.id,root.name,child.id,child.name "
        "FROM shop_type root JOIN shop_type child ON child.parent_id=root.id "
        "WHERE root.parent_id IS NULL AND root.id IN (1,2) "
        "AND child.id=(SELECT MIN(selected.id) FROM shop_type selected "
        "WHERE selected.parent_id=root.id) ORDER BY root.id")
    if district is None or {int(row[0]) for row in categories} != {1, 2}:
        raise RuntimeError("Discovery authoritative reference seed is incomplete")
    root = categories[0]
    other = categories[1]
    return {"city": district[3], "district": district[0],
            "longitude": float(district[1]), "latitude": float(district[2]),
            "category": int(root[0]), "categoryName": root[1],
            "type": int(root[2]), "typeName": root[3],
            "otherCategory": int(other[0]), "otherCategoryName": other[1],
            "otherType": int(other[2]), "otherTypeName": other[3]}


def insert_shop_projection(discovery, shop_id, reference, marker, offset,
                           score, sold, comments, category=None, type_id=None,
                           category_name=None, type_name=None):
    with discovery.cursor() as cursor:
        cursor.execute("""INSERT INTO shop_discovery_projection(
            shop_id,name,type_id,category_id,category_name,type_name,city_code,district_code,
            images,area,address,longitude,latitude,avg_price,sold,comments,score,open_hours,
            status,aggregate_version,occurred_at)
            VALUES(%s,%s,%s,%s,%s,%s,%s,%s,'','验收商圈','验收地址',%s,%s,50,%s,%s,%s,
                   '10:00-22:00','ACTIVE',1,NOW(6))""",
            (shop_id, marker + "门店" + str(offset), type_id or reference["type"],
             category or reference["category"], category_name or reference["categoryName"],
             type_name or reference["typeName"], reference["city"], reference["district"],
             reference["longitude"] + offset * 0.001,
             reference["latitude"] + offset * 0.001, sold, comments, score))


def insert_product_projection(discovery, product_id, shop_id, title, price, sold,
                              available=10, review="APPROVED", sale="ON_SALE", version=1):
    with discovery.cursor() as cursor:
        cursor.execute("""INSERT INTO product_discovery_projection(
            product_id,shop_id,title,sub_title,product_type,price_amount,market_amount,
            total_use_count,sold_count,available_stock,review_status,sale_status,
            sale_begin_time,sale_end_time,aggregate_version,occurred_at)
            VALUES(%s,%s,%s,'验收副标题','CASH',%s,%s,1,%s,%s,%s,%s,
                   DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),%s,NOW(6))""",
            (product_id, shop_id, title, price, price + 100, sold, available,
             review, sale, version))


def query_path(reference, marker, sort="RECOMMENDED", page=1, size=10,
               coordinates=False, city=None, type_id=None, category=None):
    values = {"cityCode": city or reference["city"],
              "categoryId": str(category or reference["category"]),
              "keyword": marker, "sort": sort, "page": str(page), "size": str(size)}
    if type_id is not None:
        values["typeId"] = str(type_id)
    if coordinates:
        values.update(longitude=str(reference["longitude"]),
                      latitude=str(reference["latitude"]))
    return "/v1/shops/discovery?" + urllib.parse.urlencode(values)


def data_page(response):
    if response.get("code") != "OK" or not isinstance(response.get("data"), dict):
        raise AssertionError("Discovery success envelope differs")
    return response["data"]


def verify_query_contract(discovery, reference, base, marker, owned):
    shop_ids = [base + value for value in range(1, 7)]
    owned["queryShopIds"].extend(shop_ids)
    for index, shop_id in enumerate(shop_ids, 1):
        insert_shop_projection(discovery, shop_id, reference, marker, index,
                               score=20 + index * 5, sold=index, comments=index * 2)
    product_ids = []
    for index, shop_id in enumerate(shop_ids[:4], 1):
        for rank, (price, sold) in enumerate(((500, 4), (300, 2), (700, 9)), 1):
            product_id = base + 100 + index * 10 + rank
            product_ids.append(product_id)
            owned["queryProductIds"].append(product_id)
            insert_product_projection(discovery, product_id, shop_id,
                marker + f"券{index}-{rank}", price + index, sold + index)
        hidden = base + 100 + index * 10 + 9
        product_ids.append(hidden)
        owned["queryProductIds"].append(hidden)
        insert_product_projection(discovery, hidden, shop_id, marker + "不可售", 1, 999,
                                  available=0)
    one_product = base + 200
    product_ids.append(one_product)
    owned["queryProductIds"].append(one_product)
    insert_product_projection(discovery, one_product, shop_ids[4], marker + "单券", 420, 5)

    other_shop = base + 7
    other_product = base + 207
    owned["queryShopIds"].append(other_shop)
    owned["queryProductIds"].append(other_product)
    insert_shop_projection(discovery, other_shop, reference, marker, 7, 48, 2, 3,
        category=reference["otherCategory"], type_id=reference["otherType"],
        category_name=reference["otherCategoryName"], type_name=reference["otherTypeName"])
    insert_product_projection(discovery, other_product, other_shop, marker + "跨分类券", 350, 6)

    expected_by_sort = {}
    for sort in SORTS:
        response, _ = request_json("GET", query_path(reference, marker, sort=sort,
            coordinates=sort == "DISTANCE"))
        page = data_page(response)
        ids = [int(item["shop"]["id"]) for item in page["items"]]
        if set(ids) != set(shop_ids) or page["total"] != len(shop_ids):
            raise AssertionError(sort + " filtering/count differs")
        expected_by_sort[sort] = ids
        for item in page["items"]:
            if not isinstance(item["shop"]["id"], str):
                raise AssertionError("Discovery IDs must be serialized as strings")
            vouchers = item["vouchers"]
            if len({voucher["id"] for voucher in vouchers}) != len(vouchers) or len(vouchers) > 2:
                raise AssertionError("Discovery voucher selection must be distinct and capped at two")
            if int(item["shop"]["id"]) == shop_ids[5] and vouchers:
                raise AssertionError("No-voucher shop returned voucher summaries")
            if int(item["shop"]["id"]) == shop_ids[4] and len(vouchers) != 1:
                raise AssertionError("One-voucher shop did not return exactly one voucher")
            if int(item["shop"]["id"]) in shop_ids[:4] \
                    and (len(vouchers) != 2 or item["availableVoucherCount"] != 3):
                raise AssertionError("Hot/cheap voucher selection or available count differs")

    sales = expected_by_sort["SALES"]
    if sales[:4] != list(reversed(shop_ids[:4])):
        raise AssertionError("SALES did not use all saleable and unsaleable product sales")
    if expected_by_sort["SCORE"] != list(reversed(shop_ids)):
        raise AssertionError("SCORE ordering differs")
    if expected_by_sort["DISTANCE"] != shop_ids:
        raise AssertionError("DISTANCE ordering or tie-break differs")

    page_two, _ = request_json("GET", query_path(reference, marker,
        sort="SCORE", page=2, size=2))
    if [int(item["shop"]["id"]) for item in data_page(page_two)["items"]] \
            != list(reversed(shop_ids))[2:4]:
        raise AssertionError("Discovery pagination happened before global ordering")

    override, _ = request_json("GET", query_path(reference, marker, sort="DISTANCE",
        coordinates=True, city="not-an-enabled-city"))
    if data_page(override)["total"] != len(shop_ids):
        raise AssertionError("Authoritative location did not override supplied city")

    other_path = query_path(reference, marker, category=reference["otherCategory"],
                            type_id=reference["otherType"])
    other_page, _ = request_json("GET", other_path)
    if [int(item["shop"]["id"]) for item in data_page(other_page)["items"]] != [other_shop]:
        raise AssertionError("Second top-level category or child filtering differs")

    typed_page, _ = request_json("GET", query_path(reference, marker,
        type_id=reference["type"]))
    if data_page(typed_page)["total"] != len(shop_ids):
        raise AssertionError("Primary child-category filtering differs")

    error_cases = [
        (query_path(reference, marker, sort="DISTANCE"), 400,
         "DISTANCE_REQUIRES_COORDINATES"),
        (query_path(reference, marker, sort="BROKEN"), 400, "INVALID_SHOP_SORT"),
        (query_path(reference, marker) + "&longitude=120", 400, "INCOMPLETE_COORDINATES"),
        (query_path(reference, marker, city="not-open"), 404, "CITY_NOT_FOUND"),
        (query_path(reference, marker, category=99), 400, "INVALID_CATEGORY"),
        (query_path(reference, marker, type_id=999), 400, "INVALID_CATEGORY"),
        (query_path(reference, marker, size=101), 400, "VALIDATION_FAILED"),
    ]
    for path, status, code in error_cases:
        response, _ = request_json("GET", path, expected=status)
        if response.get("code") != code:
            raise AssertionError("Discovery validation error differs: " + code)

    samples = []
    for index in range(100):
        sort = SORTS[index % len(SORTS)]
        size = (1, 10, 50)[index % 3]
        _, elapsed = request_json("GET", query_path(reference, marker, sort=sort,
            size=size, coordinates=sort == "DISTANCE"))
        samples.append(elapsed)
    metrics = {"count": len(samples), "p50Ms": round(percentile_nearest_rank(samples, 50), 3),
               "p95Ms": round(percentile_nearest_rank(samples, 95), 3),
               "maxMs": round(max(samples), 3)}
    if metrics["p95Ms"] >= 3000:
        raise AssertionError("Discovery P95 exceeded 3000ms")
    return {"shopIds": shop_ids, "productIds": product_ids,
            "sortOrders": expected_by_sort, "performance": metrics}


def verify_transaction_branches(ssh, databases, reference, base, marker, owned):
    identity, merchant = databases["identity"], databases["merchant"]
    product, trade, discovery, root = (databases[name] for name in
        ("product", "trade", "discovery", "root"))
    user_id, shop_id, product_id = base + 500, base + 510, base + 520
    phone = "139" + str(base)[-8:]
    owned.update(userId=user_id, shopId=shop_id, productId=product_id)
    with identity.cursor() as cursor:
        cursor.execute("INSERT INTO user(id,phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,%s,'')",
            (user_id, phone, PASSWORD_HASH, marker))
    with merchant.cursor() as cursor:
        cursor.execute("""INSERT INTO shop(id,name,type_id,city_code,district_code,address,x,y,sold,
            comments,score,status,source_application_id,business_hours_json,activated_at)
            VALUES(%s,%s,%s,%s,%s,'验收地址',%s,%s,0,0,50,'ACTIVE',%s,'{}',NOW())""",
            (shop_id, marker + "事务门店", reference["type"], reference["city"],
             reference["district"], reference["longitude"], reference["latitude"], shop_id))
    with product.cursor() as cursor:
        cursor.execute("""INSERT INTO voucher_product(id,shop_id,product_type,title,
            detail_media_ids_json,price_amount,market_amount,merchant_subsidy_amount,
            platform_discount_amount,total_use_count,total_stock,available_stock,sold_count,
            purchase_limit,sale_begin_time,sale_end_time,validity_type,valid_days,
            usage_rules_json,excluded_dates_json,review_status,sale_status,version)
            VALUES(%s,%s,'CASH',%s,'[]',500,700,20,30,1,20,10,0,99,
            DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),
            'DAYS_AFTER_PURCHASE',30,'[]','[]','APPROVED','ON_SALE',1)""",
            (product_id, shop_id, marker + "事务券"))
    insert_shop_projection(discovery, shop_id, reference, marker + "事务", 0, 50, 0, 0)
    login, _ = request_json("POST", "/v1/auth/password-sessions", body={
        "phone": phone, "password": "Roamly123"})
    token = login["data"]["accessToken"]
    owned["token"] = token

    def create_order(key, expected):
        owned["commandKeys"].append(reserve_key(user_id, key))
        response, _ = request_json("POST", f"/v1/voucher-products/{product_id}/orders",
            expected=expected, body={"quantity": 1}, token=token, key=key, timeout=45)
        if expected == 201:
            owned["orderIds"].append(int(response["data"]["id"]))
        return response

    commit_key = "discovery-final-commit-" + marker[-8:]
    create_order(commit_key, 201)
    committed = wait_for("Product Discovery event was not globally committed", lambda: one(product,
        "SELECT event_id,global_xid,global_outcome,delivery_state,aggregate_version "
        "FROM event_outbox WHERE aggregate_id=%s AND event_type='ProductDiscoveryChanged' "
        "ORDER BY created_at DESC LIMIT 1", (str(product_id),)),
        lambda value: value is not None and value[1] and value[2] == "COMMITTED")
    owned["productEventIds"].append(committed[0])
    if committed[3] not in {"PENDING", "SENT", "CONFIRMED"}:
        raise AssertionError("Committed Product event has invalid delivery state")
    projected = wait_for("Committed Product event did not reach Discovery", lambda: one(discovery,
        "SELECT available_stock,aggregate_version FROM product_discovery_projection WHERE product_id=%s",
        (product_id,)), lambda value: value == (9, committed[4]))
    inbox_count = one(discovery, "SELECT COUNT(*) FROM event_consumption WHERE event_id=%s",
                      (committed[0],))[0]
    if inbox_count != 1:
        raise AssertionError("Committed Product event was not consumed exactly once")

    rollback_key = "discovery-final-rollback-" + marker[-8:]
    rollback_trigger = "verify_discovery_rollback_" + marker[-8:]
    with root.cursor() as cursor:
        cursor.execute("USE roamly_trade")
        cursor.execute(trigger_sql(rollback_trigger, "voucher_order",
            f"NEW.idempotency_key='{rollback_key}'", "discovery rollback"))
    owned["triggers"].append(("roamly_trade", rollback_trigger))
    before_product = one(product, "SELECT available_stock,version FROM voucher_product WHERE id=%s",
                         (product_id,))
    before_events = set(row[0] for row in rows(product,
        "SELECT event_id FROM event_outbox WHERE aggregate_id=%s", (str(product_id),)))
    failed = create_order(rollback_key, 500)
    if failed.get("code") not in {"INTERNAL_ERROR", "ORDER_CREATE_FAILED"}:
        raise AssertionError("Rollback injection did not return a controlled error")
    wait_for("Seata rollback did not restore Product facts", lambda: (
        one(product, "SELECT available_stock,version FROM voucher_product WHERE id=%s", (product_id,)),
        set(row[0] for row in rows(product,
            "SELECT event_id FROM event_outbox WHERE aggregate_id=%s", (str(product_id),)))),
        lambda value: value == (before_product, before_events))
    with root.cursor() as cursor:
        cursor.execute("USE roamly_trade")
        cursor.execute(f"DROP TRIGGER IF EXISTS `{rollback_trigger}`")
    owned["triggers"].remove(("roamly_trade", rollback_trigger))

    unknown_key = "discovery-final-unknown-" + marker[-8:]
    unknown_trigger = "verify_discovery_unknown_" + marker[-8:]
    with root.cursor() as cursor:
        cursor.execute("USE roamly_product")
        cursor.execute(trigger_sql(unknown_trigger, "event_outbox",
            f"OLD.aggregate_id='{product_id}' AND OLD.event_type='ProductDiscoveryChanged' "
            "AND OLD.global_outcome='UNKNOWN' AND NEW.global_outcome='COMMITTED'",
            "discovery unknown"))
    owned["triggers"].append(("roamly_product", unknown_trigger))
    create_order(unknown_key, 201)
    unknown = wait_for("Injected callback failure did not retain UNKNOWN", lambda: one(product,
        "SELECT event_id,global_xid,global_outcome,delivery_state FROM event_outbox "
        "WHERE aggregate_id=%s AND event_type='ProductDiscoveryChanged' "
        "ORDER BY created_at DESC LIMIT 1", (str(product_id),)),
        lambda value: value is not None and value[2] == "UNKNOWN")
    owned["productEventIds"].append(unknown[0])
    with root.cursor() as cursor:
        cursor.execute("USE roamly_product")
        cursor.execute(f"DROP TRIGGER IF EXISTS `{unknown_trigger}`")
    owned["triggers"].remove(("roamly_product", unknown_trigger))
    recovered = wait_for("UNKNOWN Product event was not resolved from an explicit TC terminal state",
        lambda: one(product, "SELECT global_outcome,delivery_state,outcome_evidence "
            "FROM event_outbox WHERE event_id=%s", (unknown[0],)),
        lambda value: value is not None and value[0] == "COMMITTED", timeout=120)
    if recovered[2] in {None, "", "seata-status-Finished"}:
        raise AssertionError("Ambiguous Finished status must not release a Product event")
    wait_for("Recovered Product event did not reach Discovery", lambda: one(discovery,
        "SELECT aggregate_version FROM product_discovery_projection WHERE product_id=%s",
        (product_id,)), lambda value: value is not None and value[0] >= committed[4] + 1)
    return {"commit": {"xidPresent": True, "outboxCommitted": True,
                        "inboxExactlyOnce": True, "projection": list(projected)},
            "rollback": {"productFactsRestored": True, "outboxRolledBack": True},
            "unknown": {"heldBeforeExplicitResolution": True,
                        "finishedAccepted": False, "recovered": recovered[0] == "COMMITTED"}}


def cleanup(databases, owned):
    errors = []
    root, identity, merchant, product, trade, discovery = (databases[name] for name in
        ("root", "identity", "merchant", "product", "trade", "discovery"))
    for schema, trigger in list(owned["triggers"]):
        try:
            with root.cursor() as cursor:
                cursor.execute("USE `" + schema + "`")
                cursor.execute(f"DROP TRIGGER IF EXISTS `{trigger}`")
        except Exception:
            errors.append("trigger:" + trigger)
    # A failed AT branch can be registered after the TM has already received a
    # rollback result.  Seata then recovers that branch asynchronously.  Never
    # remove its fixture rows first: doing so turns a recoverable rollback into
    # a dirty undo log that requires manual calibration.
    product_id = owned.get("productId")
    if product_id is not None:
        with root.cursor() as cursor:
            cursor.execute("""SELECT COUNT(*)
                FROM roamly_seata.lock_table
                WHERE table_name='voucher_product' AND pk=%s""",
                (str(product_id),))
            if cursor.fetchone()[0]:
                raise RuntimeError(
                    "Seata still owns the Discovery fixture; preserving rows for recovery")
    try:
        request_json("DELETE", "/v1/auth/session", expected=204, token=owned.get("token"))
    except Exception:
        pass
    try:
        order_ids = list(dict.fromkeys([*owned["orderIds"], *[row[0] for row in rows(
            trade, "SELECT id FROM voucher_order WHERE product_id=%s AND user_id=%s",
            (owned.get("productId"), owned.get("userId")))] ]))
        if order_ids:
            marks = ",".join(["%s"] * len(order_ids))
            with trade.cursor() as cursor:
                cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherOrder' "
                    f"AND aggregate_id IN ({marks})", tuple(map(str, order_ids)))
                cursor.execute(f"DELETE FROM user_voucher WHERE order_id IN ({marks})",
                               tuple(order_ids))
                cursor.execute(f"DELETE FROM voucher_order WHERE id IN ({marks})",
                               tuple(order_ids))
    except Exception:
        errors.append("trade")
    try:
        if owned["productEventIds"]:
            marks = ",".join(["%s"] * len(owned["productEventIds"]))
            with product.cursor() as cursor:
                cursor.execute(f"DELETE FROM event_outbox WHERE event_id IN ({marks})",
                               tuple(owned["productEventIds"]))
        with product.cursor() as cursor:
            cursor.execute("DELETE FROM event_outbox WHERE aggregate_type='VoucherProduct' "
                "AND aggregate_id=%s AND event_type='ProductDiscoveryChanged'",
                (str(owned.get("productId")),))
            if owned["commandKeys"]:
                marks = ",".join(["%s"] * len(owned["commandKeys"]))
                cursor.execute("DELETE FROM command_deduplication WHERE caller_service='roamly-trade' "
                    "AND command_type='PRODUCT_STOCK_RESERVE' "
                    f"AND idempotency_key IN ({marks})", tuple(owned["commandKeys"]))
            cursor.execute("DELETE FROM voucher_product WHERE id=%s", (owned.get("productId"),))
    except Exception:
        errors.append("product")
    try:
        projection_products = list(dict.fromkeys(
            [*owned["queryProductIds"], owned.get("productId")]))
        projection_shops = list(dict.fromkeys(
            [*owned["queryShopIds"], owned.get("shopId")]))
        with discovery.cursor() as cursor:
            if projection_products:
                marks = ",".join(["%s"] * len(projection_products))
                cursor.execute(f"DELETE FROM product_discovery_projection WHERE product_id IN ({marks})",
                               tuple(projection_products))
            if projection_shops:
                marks = ",".join(["%s"] * len(projection_shops))
                cursor.execute(f"DELETE FROM shop_discovery_projection WHERE shop_id IN ({marks})",
                               tuple(projection_shops))
    except Exception:
        errors.append("discovery-projection")
    try:
        with merchant.cursor() as cursor:
            cursor.execute("DELETE FROM shop WHERE id=%s", (owned.get("shopId"),))
        with identity.cursor() as cursor:
            cursor.execute("DELETE FROM user_profile WHERE user_id=%s", (owned.get("userId"),))
            cursor.execute("DELETE FROM user WHERE id=%s", (owned.get("userId"),))
    except Exception:
        errors.append("identity-merchant")
    if errors:
        raise RuntimeError("Exact Discovery final cleanup failed: " + ",".join(errors))
    remaining = (one(product, "SELECT COUNT(*) FROM voucher_product WHERE id=%s",
                     (owned.get("productId"),))[0]
        + one(trade, "SELECT COUNT(*) FROM voucher_order WHERE product_id=%s",
              (owned.get("productId"),))[0]
        + one(discovery, "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id=%s",
              (owned.get("shopId"),))[0])
    if remaining:
        raise RuntimeError("Invocation-owned Discovery final rows remain")
    return {"exactOwnedRowsRemaining": 0, "temporaryTriggersRemaining": 0,
            "inboxReplayGuardsRetained": True}


def verify(ssh):
    git_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                      text=True).strip()
    disk = shared.preflight_runtime(ssh)
    before = runtime_snapshot(ssh)
    ports = published_ports(ssh)
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_610_000_000 + int(suffix)
    marker = "发现终验" + suffix
    owned = {"orderIds": [], "productEventIds": [], "commandKeys": [], "triggers": [],
             "queryShopIds": [], "queryProductIds": []}
    evidence = {"schemaVersion": 1, "gitSha": git_sha,
        "verifiedAt": datetime.now(timezone.utc).isoformat(), "allPassed": False,
        "scope": "DISCOVERY_FINAL_SINGLE_VM_ACCEPTANCE",
        "target": {"host": HOST, "gatewayPort": 18080}, "diskPreflight": disk,
        "runtimeBefore": before, "publicApi": {"method": "GET",
            "path": "/v1/shops/discovery"}, "credentialsExposed": False,
        "notClaimed": ["power-loss durability", "multi-broker or multi-instance HA",
                       "TLS/mTLS", "stage 21 full monolith parity"]}
    primary = None
    try:
        with ExitStack() as stack:
            databases = database_connections(ssh, stack)
            try:
                reference = authoritative_reference(databases["merchant"])
                transaction = verify_transaction_branches(
                    ssh, databases, reference, base, marker, owned)
                # Keep the query fixtures disjoint from the transaction shop/product
                # created above; both suites deliberately use keyword matching.
                query = verify_query_contract(databases["discovery"], reference,
                                              base + 1000, marker + "查询", owned)
                query.pop("shopIds")
                query.pop("productIds")
                evidence["transactionBranches"] = transaction
                evidence["queryParity"] = query
            except Exception as error:
                primary = error
                evidence.update(safe_failure(error))
            finally:
                try:
                    evidence["cleanup"] = cleanup(databases, owned)
                except Exception as cleanup_error:
                    evidence["cleanup"] = {"cleanupComplete": False,
                        "failureType": type(cleanup_error).__name__}
                    if primary is None:
                        primary = cleanup_error
                        evidence.update(safe_failure(cleanup_error))
                    else:
                        primary.add_note("Discovery cleanup also failed")
            if primary is not None:
                raise primary
    except Exception as error:
        if primary is None:
            primary = error
            evidence.update(safe_failure(error))
        raise
    finally:
        after = runtime_snapshot(ssh)
        evidence["runtimeAfter"] = after
        evidence["onlyGatewayPublished"] = bool(published_ports(ssh))
        evidence["runtimeUnchanged"] = before == after
        if primary is None and before != after:
            evidence.update(safe_failure(RuntimeError("runtime changed")))
            EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                                encoding="utf-8")
            raise RuntimeError("Application runtime changed during Discovery final acceptance")
        evidence["allPassed"] = primary is None and evidence.get("cleanup", {}).get(
            "exactOwnedRowsRemaining") == 0
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                            encoding="utf-8")
    return evidence


def main(argv=None):
    parse_args(argv)
    with connect() as ssh:
        evidence = verify(ssh)
    print(json.dumps({"allPassed": evidence["allPassed"],
        "p95Ms": evidence["queryParity"]["performance"]["p95Ms"],
        "runtimeUnchanged": evidence["runtimeUnchanged"],
        "onlyGatewayPublished": evidence["onlyGatewayPublished"]}, indent=2))


if __name__ == "__main__":
    main()
