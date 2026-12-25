#!/usr/bin/env bash
# الاختبار الحي النهائي (المرحلة 6) عبر جهاز/محاكي متصل بـ adb:
#   1) تثبيت APK تصحيح (debug قابل للتصحيح حتى يعمل run-as).
#   2) تشغيل التطبيق والتحقق من عدم وجود أعطال (FATAL EXCEPTION) في logcat.
#   3) التحقق من قاعدة البيانات الجديدة v3 (كل الجداول/الأعمدة + بصمة room_master_table = 3.json).
#   4) اختبار ترحيل حي حقيقي 2→3: تجهيز قاعدة v2 من 2.json مع بيانات (نموذج/تقييم/إصدار)،
#      حقنها مكان قاعدة التطبيق، إعادة التشغيل، ثم التحقق من المخطط v3 وحفظ البيانات
#      وتحديث بصمة room_master_table تلقائياً بواسطة Room.
#
# الاستخدام: scripts/ci/live_test.sh [path/to/app-debug.apk]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
PKG="com.ainucleus.studio"
ACTIVITY="$PKG/.MainActivity"
SCHEMA_DIR="$ROOT/app/schemas/com.ainucleus.studio.data.db.AppDatabase"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/nucleus-live-XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

log() { printf '• %s\n' "$*"; }
fail() { printf '✗ %s\n' "$*" >&2; exit 1; }

command -v adb >/dev/null 2>&1 || fail "adb غير متوفر في PATH"
[ -f "$APK" ] || fail "ملف APK غير موجود: $APK (ابنِه أولاً: adev ./gradlew :app:assembleDebug ...)"
[ -f "$SCHEMA_DIR/3.json" ] && [ -f "$SCHEMA_DIR/2.json" ] || fail "ملفات المخططات 2.json/3.json مفقودة"

STATE="$(adb get-state 2>/dev/null || true)"
if [ "$STATE" != "device" ]; then
  fail "لا يوجد جهاز adb متصل (get-state='${STATE:-none}'). افتح AntiGem → الإعدادات → ADB Connect واتصل ثم أعد المحاولة."
fi

# إطلاق التطبيق، انتظار استقراره، التحقق من بقاء العملية وخلو سجلها من الأعطال
launch_app() {
  local label="$1"
  adb shell am force-stop "$PKG" >/dev/null
  adb logcat -c >/dev/null 2>&1 || true
  adb shell am start -W -n "$ACTIVITY" >/dev/null
  sleep 6
  PID="$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)"
  if [ -z "$PID" ]; then
    adb logcat -d -t 300 | tail -100 >&2 || true
    fail "[$label] التطبيق لم يبدأ (pid فارغ)"
  fi
  if adb logcat -d --pid="$PID" 2>/dev/null | grep -qE "FATAL EXCEPTION|AndroidRuntime: Shutting down VM"; then
    adb logcat -d --pid="$PID" | tail -150 >&2 || true
    fail "[$label] عطل (Crash) عند تشغيل التطبيق"
  fi
  log "[$label] التطبيق يعمل (pid=$PID) بلا أعطال"
}

# انتظار إنشاء قاعدة البيانات من Room (حتى 30 ثانية)
wait_for_db() {
  local i
  for i in $(seq 1 30); do
    if adb shell "run-as $PKG sh -c 'test -f databases/ainucleus.db'" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  fail "لم تُنشأ databases/ainucleus.db خلال 30 ثانية"
}

# إيقاف التطبيق ثم سحب القاعدة مع ملفات WAL/SHM (لأن force-stop قد لا يُفرّغ WAL) إلى مجلد على المضيف.
# يضع مسار القاعدة المسحوبة في المتغير العام DB_OUT.
stop_and_pull_db() {
  local dir="$1"
  mkdir -p "$dir"
  adb shell am force-stop "$PKG" >/dev/null
  sleep 1
  adb shell "run-as $PKG sh -c 'cat databases/ainucleus.db'" > "$dir/ainucleus.db" 2>/dev/null || true
  [ -s "$dir/ainucleus.db" ] || fail "تعذّر سحب databases/ainucleus.db (هل APK تصحيح debug؟ run-as يتطلب debuggable)"
  local ext
  for ext in wal shm; do
    if adb shell "run-as $PKG sh -c 'test -f databases/ainucleus.db-$ext'" >/dev/null 2>&1; then
      adb shell "run-as $PKG sh -c 'cat databases/ainucleus.db-$ext'" > "$dir/ainucleus.db-$ext" 2>/dev/null || true
    fi
  done
  DB_OUT="$dir/ainucleus.db"
}

# تدقيق قاعدة مسحوبة مقابل 3.json (المخطط الكامل + بصمة Room + بيانات الترحيل)
verify_db() {
  python3 - "$1" "$SCHEMA_DIR/3.json" "$2" <<'PY'
import json, sqlite3, sys
db_path, schema_path, mode = sys.argv[1], sys.argv[2], sys.argv[3]
schema = json.load(open(schema_path, encoding="utf-8"))["database"]
conn = sqlite3.connect(db_path)
tables = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'")}
expected_tables = {e["tableName"] for e in schema["entities"]}
missing_tables = expected_tables - tables
assert not missing_tables, f"جداول مفقودة: {sorted(missing_tables)}"
for e in schema["entities"]:
    t = e["tableName"]
    cols = {r[1]: (r[2].upper(), r[3] != 0 or r[5] > 0, r[4], r[5]) for r in conn.execute(f"PRAGMA table_info(`{t}`)")}
    pk_cols = e["primaryKey"]["columnNames"]
    exp = {f["columnName"]: (f["affinity"].upper(), bool(f["notNull"]),
                             None if f.get("defaultValue") is None else str(f["defaultValue"]),
                             pk_cols.index(f["columnName"]) + 1 if f["columnName"] in pk_cols else 0)
           for f in e["fields"]}
    act = {name: (typ, nn, None if dflt is None else str(dflt), pk) for name, (typ, nn, dflt, pk) in cols.items()}
    assert act == exp, f"أعمدة {t} لا تطابق 3.json: متوقع={exp} فعلي={act}"
hash_row = conn.execute("SELECT identity_hash FROM room_master_table WHERE id = 42").fetchone()
assert hash_row and hash_row[0] == schema["identityHash"], \
    f"بصمة room_master_table غير مطابقة لـ 3.json: {hash_row} != {schema['identityHash']}"
if mode == "upgrade":
    row = conn.execute("SELECT name,status,sha256Actual,errorMessage,lastVerifiedAt FROM models WHERE id=1").fetchone()
    assert row == ("LiveV2Model", "verified", "aa11", None, 0), f"بيانات النموذج لم تُحفظ بعد الترحيل: {row}"
    ev = conn.execute("SELECT totalQuestions,correctAnswers,f1Score FROM evaluations WHERE id=1").fetchone()
    assert ev == (10, 7, 0.0), f"بيانات التقييم لم تُحفظ: {ev}"
    ver = conn.execute("SELECT versionLabel,sizeBytes,lastVerifiedAt FROM model_versions WHERE id=1").fetchone()
    assert ver == ("v0", 0, 0), f"بيانات الإصدار لم تُحفظ: {ver}"
print("OK")
PY
}

# ---------------------------------------------------------------- 1) التثبيت
log "تثبيت APK: $APK"
adb install -r "$APK" >/dev/null || fail "فشل تثبيت APK"
APK_VERSION="$(adb shell dumpsys package "$PKG" | grep -m1 versionName | tr -d '\r' | awk '{print $NF}' || true)"
log "الإصدار المثبّت: ${APK_VERSION:-غير معروف}"

# ---------------------------------------------------------------- 2) قاعدة جديدة + تشغيل أول
log "تشغيل أول: إنشاء قاعدة v3 جديدة"
launch_app "fresh"
wait_for_db
adb shell uiautomator dump /sdcard/nucleus_ui.xml >/dev/null 2>&1 || true
adb exec-out cat /sdcard/nucleus_ui.xml > "$WORK/ui_fresh.xml" 2>/dev/null || true
if [ -s "$WORK/ui_fresh.xml" ]; then
  if grep -q "com.ainucleus.studio" "$WORK/ui_fresh.xml"; then
    log "شجرة الواجهة تؤكد أن التطبيق في المقدمة ($(wc -c < "$WORK/ui_fresh.xml") بايت)"
  else
    log "تحذير: شجرة uiautomator لا تذكر حزمة التطبيق (قد يكون الجهاز مقفلاً)"
  fi
fi
stop_and_pull_db "$WORK/fresh"
verify_db "$DB_OUT" fresh >/dev/null || fail "تدقيق قاعدة v3 الجديدة فشل"
log "قاعدة v3 الجديدة سليمة: المخطط كامل + بصمة Room مطابقة"

# ---------------------------------------------------------------- 3) ترحيل حي 2 → 3
log "تجهيز قاعدة v2 (ببيانات) من 2.json"
python3 - "$SCHEMA_DIR/2.json" "$WORK/v2.db" <<'PY'
import json, sqlite3, sys
schema_path, out = sys.argv[1], sys.argv[2]
schema = json.load(open(schema_path, encoding="utf-8"))["database"]
conn = sqlite3.connect(out)
conn.execute("PRAGMA foreign_keys = ON")
for e in schema["entities"]:
    t = e["tableName"]
    conn.execute(e["createSql"].replace("${TABLE_NAME}", t))
    for idx in e.get("indices", []):
        conn.execute(idx["createSql"].replace("${TABLE_NAME}", t))
for q in schema.get("setupQueries", []):
    conn.execute(q)
conn.execute("""INSERT INTO models (id,name,version,filePath,downloadUrl,expectedSizeBytes,downloadedBytes,
    sha256Expected,sha256Actual,status,quantization,format,isActive,createdAt,updatedAt,errorMessage)
    VALUES (1,'LiveV2Model','1.0','/models/live.gguf','',1048576,1048576,'aa11','aa11','verified','Q4_K_M','gguf',1,100,200,NULL)""")
conn.execute("""INSERT INTO evaluations (id,modelId,modelVersion,evalType,totalQuestions,correctAnswers,accuracy,
    avgLatencyMs,notes,passed,createdAt) VALUES (1,1,'1.0','comprehension',10,7,0.7,1200,NULL,1,500)""")
conn.execute("""INSERT INTO model_versions (id,modelId,versionLabel,versionCode,parentVersion,trainingMethod,
    datasetId,filePath,sha256,status,notes,createdAt)
    VALUES (1,1,'v0',0,NULL,'base',NULL,'/models/live.gguf','aa11','current',NULL,700)""")
conn.execute("PRAGMA user_version = 2")
conn.commit()
conn.close()
PY

log "حقن قاعدة v2 مكان قاعدة التطبيق ثم إعادة التشغيل لاختبار الترحيل على الجهاز"
adb shell am force-stop "$PKG" >/dev/null
adb shell "run-as $PKG sh -c 'rm -f databases/ainucleus.db-wal databases/ainucleus.db-shm databases/ainucleus.db-journal'" >/dev/null || true
adb shell "run-as $PKG sh -c 'cat > databases/ainucleus.db'" < "$WORK/v2.db" || fail "تعذّر حقن قاعدة v2 (run-as)"
launch_app "upgrade"
sleep 2
stop_and_pull_db "$WORK/upgraded"
verify_db "$DB_OUT" upgrade >/dev/null || {
  cp -r "$WORK/upgraded" "${TMPDIR:-/tmp}/nucleus_upgraded_failed" 2>/dev/null || true
  fail "تدقيق الترحيل الحي 2→3 فشل (نسخة القاعدة محفوظة في ${TMPDIR:-/tmp}/nucleus_upgraded_failed)"
}
log "ترحيل قاعدة البيانات 2→3 على الجهاز نجح: المخطط v3 + بصمة Room محدّثة + البيانات محفوظة"

# ---------------------------------------------------------------- 4) تشغيل أخير + فحص السجل
launch_app "final"
sleep 2
if adb logcat -d --pid="$PID" 2>/dev/null | grep -qE "FATAL EXCEPTION|SQLiteException|Room.*Migration"; then
  adb logcat -d --pid="$PID" | grep -E "FATAL EXCEPTION|SQLiteException|Room" | tail -60 >&2 || true
  fail "ظهرت أخطاء قاعدة بيانات/أعطال في السجل"
fi
adb shell am force-stop "$PKG" >/dev/null || true
log "✓ الاختبار الحي النهائي نجح: تثبيت + تشغيل + قاعدة v3 جديدة + ترحيل حي 2→3 مع حفظ البيانات + بلا أعطال"
