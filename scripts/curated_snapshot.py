"""Load isolated Roamly Cloud developer fixtures, never a running service's database.

Each domain receives its own local snapshot. This is a database-only acceptance
fixture, not a substitute for Flyway history or the service bootstrap job.
"""

from pathlib import Path
import os, re, argparse
import pymysql
from pymysql.constants import CLIENT

ROOT = Path(__file__).resolve().parents[1]
DOMAINS = (
    "identity merchant product content platform trade finance support discovery".split()
)


def create(cur, domain, db):
    cur.execute(
        "CREATE DATABASE " + db + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
    )
    cur.execute("USE " + db)
    folder = ROOT / ("roamly-" + domain) / "src/main/resources/db/migration"
    for file in sorted(
        folder.glob("V*.sql"), key=lambda p: int(p.name[1:].split("_")[0])
    ):
        sql = file.read_text("utf-8-sig")
        if re.search(r"(?im)^\s*(use\s|drop database|create database)", sql):
            raise ValueError(file)
        cur.execute(sql)
        while cur.nextset():
            pass


def select(cur, table, fields="*"):
    cur.execute("SELECT " + fields + " FROM " + table)
    return [dict(zip((v[0] for v in cur.description), row)) for row in cur.fetchall()]


def insert(cur, table, rows):
    if not rows:
        return
    keys = tuple(rows[0])
    sql = (
        "INSERT INTO "
        + table
        + " ("
        + ",".join("`" + k + "`" for k in keys)
        + ") VALUES ("
        + ",".join(["%s"] * len(keys))
        + ")"
    )
    cur.executemany(sql, [tuple(row[k] for k in keys) for row in rows])


def project(c, shops, types, products):
    labels = {t["id"]: t for t in types}
    rows = []
    for item in shops:
        row = {
            k: item[k]
            for k in "name type_id city_code district_code images area address avg_price sold comments score open_hours status".split()
        }
        sub = labels[item["type_id"]]
        parent = labels[sub["parent_id"]]
        row.update(
            shop_id=item["id"],
            longitude=item["x"],
            latitude=item["y"],
            type_name=sub["name"],
            category_name=parent["name"],
            category_id=parent["id"],
            aggregate_version=item["version"],
            occurred_at=item["update_time"],
        )
        rows.append(row)
    insert(c, "shop_discovery_projection", rows)
    rows = []
    for item in products:
        row = {
            k: item[k]
            for k in "shop_id title sub_title product_type price_amount market_amount total_use_count sold_count available_stock review_status sale_status sale_begin_time sale_end_time".split()
        }
        row.update(
            product_id=item["id"],
            aggregate_version=item["version"],
            occurred_at=item["update_time"],
        )
        rows.append(row)
    insert(c, "product_discovery_projection", rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True)
    parser.add_argument("--batch", required=True)
    args = parser.parse_args()
    if not re.fullmatch("pilot57_new_[a-f0-9]{8}", args.source) or not re.fullmatch(
        "[a-z0-9]{1,10}", args.batch
    ):
        parser.error("Only clean pilot databases allowed")
    db = pymysql.connect(
        host=os.environ["DB_HOST"],
        port=int(os.getenv("DB_PORT", "3306")),
        user=os.environ["DB_USERNAME"],
        password=os.environ["DB_PASSWORD"],
        charset="utf8mb4",
        client_flag=CLIENT.MULTI_STATEMENTS,
    )
    c = db.cursor()
    c.execute("USE " + args.source)
    data = {}
    for domain in DOMAINS:
        path = (
            ROOT
            / ("roamly-" + domain)
            / "src/main/resources/db/migration/V1__owned_business_baseline.sql"
        )
        for name in re.findall(r"CREATE TABLE [`]?([a-z_]+)", path.read_text("utf8")):
            data[name] = select(c, name)
    if (
        len(data["shop"]),
        len(data["post"]),
        len(data["shop_review"]),
        len(data["voucher_order"]),
    ) != (57, 60, 240, 52):
        raise ValueError("Unexpected fixture counts")
    if any(
        not o["idempotency_key"].startswith("seed-order-")
        for o in data["voucher_order"]
    ):
        raise ValueError("Non-fixture orders")
    products = {p["id"]: p for p in data["voucher_product"]}
    orders = {o["id"]: o for o in data["voucher_order"]}
    for v in data["user_voucher"]:
        for f in ("refund_anytime", "refund_expired"):
            v[f] = products[v["product_id"]][f]
    for s in data["shop"]:
        s["discovery_version"] = s["version"]
    for r in data["voucher_refund"]:
        r["product_title"] = orders[r["order_id"]]["product_title"]
    for attachment in data["customer_service_attachment"]:
        if (attachment["ticket_id"], attachment["message_id"], attachment["id"]) != (150001, 151001, 152001):
            raise ValueError("Unexpected support attachment")
        attachment.update(object_key="customer-service/150001/152001.png", bucket_name="roamly-business",
                          byte_size=(ROOT / "scripts/fixtures/refund-demo.png").stat().st_size)
    for domain in DOMAINS:
        target = "roamly_test_" + args.batch + "_" + domain
        c.execute(
            "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name=%s",
            (target,),
        )
        fresh = not c.fetchone()[0]
        if fresh:
            create(c, domain, target)
        else:
            c.execute("USE " + target)
        c.execute("SHOW TABLES")
        tables = {t[0] for t in c.fetchall()}
        for name in sorted(tables & data.keys()):
            if fresh and name not in (
                "city",
                "district",
                "shop_type",
                "content_section",
            ):
                insert(c, name, data[name])
            c.execute("SELECT COUNT(*) FROM " + name)
            if c.fetchone()[0] != len(data[name]):
                raise ValueError("Unexpected table size: " + name)
            compare = {
                "post": "title content shop_id",
                "shop_review": "content shop_id score",
                "voucher_order": "shop_id product_id pay_amount status",
                "voucher_product": "shop_id title price_amount sale_status",
                "shop": "city_code district_code type_id name address images x y status",
                "media_asset": "storage_path bound_id",
                "business_media_asset": "object_key owner_id",
                "customer_service_attachment": "object_key bucket_name byte_size ticket_id message_id",
                "city": "name status",
                "district": "name city_code status",
            }
            if name in compare:
                id_field = "code" if name in ("city", "district") else "id"
                cols = [id_field] + compare[name].split()

                def values(items):
                    return {tuple(row[k] for k in cols) for row in items}

                if values(select(c, name)) != values(data[name]):
                    raise ValueError("Content mismatch: " + name)
        if domain == "discovery":
            if fresh:
                project(c, data["shop"], data["shop_type"], data["voucher_product"])
            for name, key, expected, fields in [
                (
                    "shop_discovery_projection",
                    "shop_id",
                    data["shop"],
                    "name city_code type_id images address",
                ),
                (
                    "product_discovery_projection",
                    "product_id",
                    data["voucher_product"],
                    "shop_id title price_amount sale_status",
                ),
            ]:
                rows = select(c, name)

                def index(items, col):
                    return {
                        row[col]: tuple(row[k] for k in fields.split()) for row in items
                    }

                if index(rows, key) != index(expected, "id"):
                    raise ValueError(name + " mismatch")
        if domain == "merchant":
            if {(s["id"], s["name"], s["images"]) for s in select(c, "shop")} != {
                (s["id"], s["name"], s["images"]) for s in data["shop"]
            }:
                raise ValueError("Shop mismatch")
        db.commit()
        print(target, "initialized" if fresh else "verified", flush=True)
    db.close()


if __name__ == "__main__":
    main()
