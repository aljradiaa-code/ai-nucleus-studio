#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""حارس مخطط Room وترحيلات قاعدة البيانات (المرحلة 6) — stdlib فقط.

يتحقق في CI (بدون Gradle/Android SDK) من:
  1) أن `@Database` يعلن `exportSchema = true` والإصدار الحالي يطابق أحدث ملف مخطط مُصدَّر.
  2) أن `AppDatabase` يربط الترحيلات الصريحة `addMigrations(*AppMigrations.ALL)` ولا يستخدم
     `fallbackToDestructiveMigration` (لا ترحيل مدمّر).
  3) أن كل ترحيل في `AppMigrations` (SQL + Migration + sqlByEdge) متسق وسلسلة بلا فجوات
     من أقدم مخطط محفوظ إلى الإصدار الحالي، وكل عباراته `ALTER TABLE ... ADD COLUMN` آمنة.
  4) محاكاة فعلية لكل ترحيل عبر sqlite3: بناء قاعدة من مخطط `from.json`، تنفيذ عبارات SQL
     حرفياً كما ينفّذها Room، ثم مقارنة المخطط الناتج كاملاً (جداول/أعمدة/أنواع/قيم افتراضية/
     مفاتيح/فهارس/مفاتيح أجنبية) مع `to.json`.

الاستخدام: python3 scripts/ci/verify_room_schema.py
"""

from __future__ import annotations

import json
import re
import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DB_DIR = ROOT / "app/src/main/java/com/ainucleus/studio/data/db"
SCHEMA_DIR = ROOT / "app/schemas/com.ainucleus.studio.data.db.AppDatabase"
APP_DB_KT = DB_DIR / "AppDatabase.kt"
MIGRATIONS_KT = DB_DIR / "AppMigrations.kt"


def fail(msg: str) -> None:
    print(f"✗ {msg}", file=sys.stderr)
    raise SystemExit(1)


def load_schema(version: int) -> dict:
    f = SCHEMA_DIR / f"{version}.json"
    if not f.is_file():
        fail(f"ملف المخطط {version}.json مفقود في {SCHEMA_DIR.relative_to(ROOT)}")
    return json.loads(f.read_text(encoding="utf-8"))["database"]


def parse_app_database(db_version: int) -> None:
    src = APP_DB_KT.read_text(encoding="utf-8")
    if "fallbackToDestructiveMigration" in src:
        fail("AppDatabase.kt يستخدم fallbackToDestructiveMigration — الترحيل المدمّر ممنوع")
    if "addMigrations(*AppMigrations.ALL)" not in src:
        fail("AppDatabase.kt لا يربط addMigrations(*AppMigrations.ALL)")
    if not re.search(r"exportSchema\s*=\s*true", src):
        fail("AppDatabase.kt يجب أن يعلن exportSchema = true")
    m = re.search(r"@Database\([^)]*version\s*=\s*(\d+)", src, re.S)
    if not m:
        fail("لم يُعثر على رقم إصدار @Database في AppDatabase.kt")
    declared = int(m.group(1))
    if declared != db_version:
        fail(f"إصدار @Database={declared} لا يطابق أحدث ملف مخطط مُصدَّر ({db_version}.json)")


def parse_migrations() -> tuple[dict[tuple[int, int], list[str]], dict[tuple[int, int], tuple[int, int]], list[tuple[int, int]]]:
    src = MIGRATIONS_KT.read_text(encoding="utf-8")
    sql_blocks = {
        (int(a), int(b)): re.findall(r'"((?:[^"\\]|\\.)*)"', body)
        for a, b, body in re.findall(
            r"SQL_(\d+)_(\d+)\s*:\s*List<String>\s*=\s*listOf\((.*?)\)", src, re.S
        )
    }
    migrations = {
        (int(a), int(b)): (int(a), int(b))
        for a, b in re.findall(r"MIGRATION_(\d+)_(\d+)\s*:\s*Migration", src)
    }
    edges = {
        (int(a), int(b)): (int(c), int(d))
        for a, b, c, d in re.findall(
            r"\(\s*(\d+)\s+to\s+(\d+)\s*\)\s+to\s+SQL_(\d+)_(\d+)", src
        )
    }
    return sql_blocks, migrations, edges


def make_db(schema: dict) -> sqlite3.Connection:
    conn = sqlite3.connect(":memory:")
    conn.execute("PRAGMA foreign_keys = ON")
    for e in schema["entities"]:
        table = e["tableName"]
        conn.execute(e["createSql"].replace("${TABLE_NAME}", table))
        for idx in e.get("indices", []):
            conn.execute(idx["createSql"].replace("${TABLE_NAME}", table))
    for q in schema.get("setupQueries", []):
        conn.execute(q)
    return conn


def assert_schema_matches(conn: sqlite3.Connection, schema: dict, label: str) -> None:
    expected_tables = {e["tableName"] for e in schema["entities"]}
    actual_tables = {
        r[0]
        for r in conn.execute(
            "SELECT name FROM sqlite_master WHERE type='table' "
            "AND name NOT LIKE 'sqlite_%' AND name <> 'room_master_table'"
        )
    }
    if expected_tables != actual_tables:
        fail(f"[{label}] الجداول لا تطابق المخطط: متوقع={sorted(expected_tables)} فعلي={sorted(actual_tables)}")

    expected_views = {v["name"] for v in schema.get("views", [])}
    actual_views = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='view'")}
    if expected_views != actual_views:
        fail(f"[{label}] views لا تطابق المخطط: متوقع={sorted(expected_views)} فعلي={sorted(actual_views)}")

    for e in schema["entities"]:
        table = e["tableName"]
        pk_cols = e["primaryKey"]["columnNames"]

        # الأعمدة
        actual_cols = {}
        for row in conn.execute(f"PRAGMA table_info(`{table}`)"):
            name, typ, notnull, dflt, pk = row[1], row[2], row[3], row[4], row[5]
            actual_cols[name] = (
                typ.strip().upper(),
                notnull != 0 or pk > 0,
                None if dflt is None else str(dflt).strip(),
                pk,
            )
        expected_cols = {}
        for f in e["fields"]:
            col = f["columnName"]
            dflt = f.get("defaultValue", None)
            expected_cols[col] = (
                f["affinity"].strip().upper(),
                bool(f["notNull"]),
                None if dflt is None else str(dflt).strip(),
                (pk_cols.index(col) + 1) if col in pk_cols else 0,
            )
        if actual_cols != expected_cols:
            diff = {k: (expected_cols.get(k), actual_cols.get(k)) for k in set(actual_cols) | set(expected_cols) if expected_cols.get(k) != actual_cols.get(k)}
            fail(f"[{label}] أعمدة {table} لا تطابق المخطط (متوقع، فعلي): {diff}")

        # الفهارس
        actual_idx = set()
        for row in conn.execute(f"PRAGMA index_list(`{table}`)"):
            iname, unique = row[1], row[2]
            if iname.startswith("sqlite_autoindex_"):
                continue
            cols = tuple(r[2] for r in conn.execute(f"PRAGMA index_info(`{iname}`)"))
            actual_idx.add((iname, unique != 0, cols))
        expected_idx = {
            (idx["name"], bool(idx.get("unique", False)), tuple(idx["columnNames"]))
            for idx in e.get("indices", [])
        }
        if actual_idx != expected_idx:
            fail(f"[{label}] فهارس {table} لا تطابق المخطط: متوقع={sorted(expected_idx)} فعلي={sorted(actual_idx)}")

        # المفاتيح الأجنبية
        fk_rows: dict[int, list[tuple]] = {}
        for row in conn.execute(f"PRAGMA foreign_key_list(`{table}`)"):
            fk_rows.setdefault(row[0], []).append(row)
        actual_fk = set()
        for rows in fk_rows.values():
            rows.sort(key=lambda r: r[1])
            actual_fk.add((
                tuple(r[3] for r in rows), rows[0][2], tuple(r[4] for r in rows),
                rows[0][6].upper(), rows[0][5].upper(),
            ))
        expected_fk = {
            (tuple(fk["columns"]), fk["table"], tuple(fk["referencedColumns"]),
             fk.get("onDelete", "NO ACTION").upper(), fk.get("onUpdate", "NO ACTION").upper())
            for fk in e.get("foreignKeys", [])
        }
        if actual_fk != expected_fk:
            fail(f"[{label}] مفاتيح {table} الأجنبية لا تطابق المخطط: متوقع={sorted(expected_fk)} فعلي={sorted(actual_fk)}")


def schema_diff_columns(v_from: dict, v_to: dict) -> set[tuple[str, str, str, str | None]]:
    def cols(schema: dict) -> dict[tuple[str, str], tuple[str, str, str | None]]:
        out = {}
        for e in schema["entities"]:
            for f in e["fields"]:
                d = f.get("defaultValue", None)
                out[(e["tableName"], f["columnName"])] = (
                    f["affinity"].upper(), bool(f["notNull"]), None if d is None else str(d)
                )
        return out

    old, new = cols(v_from), cols(v_to)
    tables_old = {e["tableName"] for e in v_from["entities"]}
    tables_new = {e["tableName"] for e in v_to["entities"]}
    if tables_old != tables_new:
        fail(f"تغيّرت قائمة الجداول بين المخططين: قديم={sorted(tables_old)} جديد={sorted(tables_new)}")
    removed = set(old) - set(new)
    if removed:
        fail(f"ترحيل مدمّر: أعمدة محذوفة {sorted(removed)}")
    changed = {k for k in old if k in new and old[k] != new[k]}
    if changed:
        fail(f"ترحيل مدمّر: أعمدة معدّلة {sorted(changed)}")
    return {(t, c, a, d) for (t, c), (a, _n, d) in new.items() if (t, c) not in old}


def norm_default(d: str | None) -> str | None:
    if d is None:
        return None
    try:
        f = float(d)
        return str(int(f)) if f == int(f) else str(f)
    except ValueError:
        return d


def main() -> int:
    schema_files = sorted(
        int(p.stem) for p in SCHEMA_DIR.glob("*.json") if p.stem.isdigit()
    )
    if not schema_files:
        fail("لا توجد ملفات مخطط مُصدَّرة")
    latest = schema_files[-1]
    parse_app_database(latest)

    sql_blocks, migrations, edges = parse_migrations()
    if not sql_blocks:
        fail("لم يُعثر على أي SQL_x_y في AppMigrations.kt")
    if set(sql_blocks) != set(migrations):
        fail(f"SQL_x_y و MIGRATION_x_y غير متطابقين: sql={sorted(sql_blocks)} migrations={sorted(migrations)}")
    if set(sql_blocks) != set(edges):
        fail(f"sqlByEdge لا يطابق تعريفات SQL_x_y: map={sorted(edges)} defs={sorted(sql_blocks)}")
    for edge, (c, d) in edges.items():
        if edge != (c, d):
            fail(f"sqlByEdge يشير إلى SQL_{c}_{d} في المدخل {edge}")

    # سلسلة ترحيلات متصلة من أقدم مخطط محفوظ إلى الأحدث
    expected_edges = set(zip(schema_files, schema_files[1:]))
    if set(edges) != expected_edges:
        fail(f"الترحيلات لا تطابق أزواج المخططات المتتالية: متوقع={sorted(expected_edges)} فعلي={sorted(edges)}")

    for a, b in sorted(edges):
        stmts = sql_blocks[(a, b)]
        if not stmts:
            fail(f"SQL_{a}_{b} فارغ")
        for sql in stmts:
            up = sql.strip().upper()
            if not (up.startswith("ALTER TABLE ") and " ADD COLUMN " in up):
                fail(f"عبارة ترحيل غير آمنة في SQL_{a}_{b}: {sql}")
            if any(tok in up for tok in ("DROP ", "DELETE ", "TRUNCATE")):
                fail(f"عبارة ترحيل مدمّرة في SQL_{a}_{b}: {sql}")

        v_from, v_to = load_schema(a), load_schema(b)
        if v_from["version"] != a or v_to["version"] != b:
            fail(f"رقم الإصدار داخل ملفات المخطط لا يطابق اسم الملف ({a}→{b})")

        # 1) SQL يجب أن يضيف بالضبط الأعمدة الجديدة بين المخططين
        added = schema_diff_columns(v_from, v_to)
        parsed = set()
        rx = re.compile(
            r"ALTER\s+TABLE\s+[`\"]?(\w+)[`\"]?\s+ADD\s+COLUMN\s+[`\"]?(\w+)[`\"]?\s+(\w+)"
            r"(?:\s+NOT\s+NULL)?(?:\s+DEFAULT\s+(\S+))?",
            re.I,
        )
        for sql in stmts:
            m = rx.fullmatch(sql.strip())
            if not m:
                fail(f"تعذّر تحليل عبارة SQL_{a}_{b}: {sql}")
            t, c, aff, dflt = m.groups()
            parsed.add((t, c, aff.upper(), norm_default(dflt)))
        expected = {(t, c, aff, norm_default(d)) for t, c, aff, d in added}
        if parsed != expected:
            fail(f"SQL_{a}_{b} لا يطابق الفارق بين {a}.json و{b}.json: متوقع={sorted(expected)} فعلي={sorted(parsed)}")

        # 2) محاكاة فعلية: بناء v_from ثم تطبيق SQL ثم مقارنة كاملة مع v_to
        conn = make_db(v_from)
        assert_schema_matches(conn, v_from, f"{a}.json قبل الترحيل")
        for sql in stmts:
            conn.execute(sql)
        assert_schema_matches(conn, v_to, f"بعد ترحيل {a}→{b}")
        conn.close()

        # 3) لا تغيير في هوية المخطط بين إصدارين مختلفين
        if v_from.get("identityHash") == v_to.get("identityHash"):
            fail(f"identityHash مكرر بين {a}.json و{b}.json")

    print(f"✓ حارس مخطط Room نجح: الإصدار {latest}، الترحيلات {sorted(edges)}، العبارات {sum(len(v) for v in sql_blocks.values())}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
